package com.mihir.expenses.importers;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.classify.*;
import com.mihir.expenses.importers.ImportViews.*;
import com.mihir.expenses.importers.excel.PpfXlsxParser;
import com.mihir.expenses.importers.pdf.PdfExtractor;
import com.mihir.expenses.importers.pdf.PdfPage;
import com.mihir.expenses.bills.BillMatcher;
import com.mihir.expenses.cards.CardImportService;
import com.mihir.expenses.cards.CardPaymentMatcher;
import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.ppf.PpfReconciler;
import com.mihir.expenses.ppf.PpfService;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.*;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ImportService {
    private static final Logger log = LoggerFactory.getLogger(ImportService.class);
    static final String PARSER_VERSION = "2";   // 2: PDF import, leading zeros ignored in numeric refs
    private static final Set<String> EDITABLE = Set.of("description", "categoryId", "txnType");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper om;
    private final CounterpartyService counterparties;
    private final TransferMatcher matcher;
    private final InvestmentLinker linker;
    private final PpfService ppf;
    private final PpfReconciler ppfReconciler;
    private final BillMatcher bills;
    private final CardImportService cards;
    private final CardPaymentMatcher cardPayments;
    private final ImportClassifier classifier;
    private final Clock clock;
    /** Every {@code @Component} implementing the parser interfaces, in {@code @Order}: adding a bank means adding a class, not editing this one. */
    private final List<BankParser> parsers;
    private final List<PdfBankParser> pdfParsers;
    private final StatementStore statements;

    public ImportService(JdbcClient jdbc, TransactionTemplate tx, ObjectMapper om, CounterpartyService counterparties, TransferMatcher matcher, InvestmentLinker linker,
                         PpfService ppf, PpfReconciler ppfReconciler, BillMatcher bills,
                         CardImportService cards, CardPaymentMatcher cardPayments,
                         ImportClassifier classifier, Clock clock,
                         List<BankParser> parsers, List<PdfBankParser> pdfParsers, StatementStore statements) {
        this.statements = statements;
        this.clock = clock; this.parsers = parsers; this.pdfParsers = pdfParsers;
        this.jdbc = jdbc; this.tx = tx; this.om = om;
        this.counterparties = counterparties; this.matcher = matcher; this.linker = linker;
        this.ppf = ppf; this.ppfReconciler = ppfReconciler; this.bills = bills;
        this.cards = cards; this.cardPayments = cardPayments; this.classifier = classifier;
        UploadLimits.applyPoiLimits();
    }

    // ------------------------------------------------------------------ upload -> preview

    public ImportPreview upload(long userId, String fileName, byte[] bytes, String password, Long selectedAccountId) {
        // a PPF account statement is the PPF holding's own ledger, not a bank account's transactions
        FormatDetector.Format detected = FormatDetector.detect(bytes);
        boolean isCard = false;
        if (detected == FormatDetector.Format.XLSX || detected == FormatDetector.Format.XLS_OR_ENCRYPTED) {
            Workbook opened;
            try { opened = WorkbookFactory.create(new ByteArrayInputStream(bytes), password == null || password.isBlank() ? null : password); }
            catch (Exception e) { opened = null; }   // not readable here (e.g. password missing): the bank path below reports it
            if (opened != null) {
                try (Workbook wb = opened) {
                    Sheet sh = wb.getSheetAt(0);
                    if (PpfXlsxParser.isPpf(sh)) return ppf.upload(userId, fileName, bytes, sh);
                    isCard = CardXlsParser.isCard(sh);
                } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            }
        }
        String sha = DedupeKeys.sha256(bytes);
        statements.save(sha, bytes);
        Optional<Map<String, Object>> existing = jdbc.sql("SELECT id, status, error_details FROM statement_imports WHERE file_sha256 = ?")
                .param(sha).query().listOfRows().stream().findFirst();
        if (existing.isPresent()) {
            long id = ((Number) existing.get().get("id")).longValue();
            if (!ownsImport(id, userId))
                throw new ImportException(409, "This exact file was already imported under another user.");
            // a preview that failed its checks can't be committed, so parse the file again: a fixed parser or check then applies to it
            boolean blocked = "previewed".equals(existing.get().get("status"))
                    && String.valueOf(existing.get().get("error_details")).contains("\"ok\":false");
            if ("failed".equals(existing.get().get("status")) || blocked) jdbc.sql("DELETE FROM statement_imports WHERE id = ?").param(id).update();
            else return detail(userId, id).withAlreadyImported(true);
        }

        if (isCard) return detail(userId, cards.upload(userId, fileName, bytes, password, selectedAccountId, sha));   // credit-card statement: own parser, same preview / commit flow

        FormatDetector.Format fmt = FormatDetector.detect(bytes);
        if (fmt == FormatDetector.Format.UNKNOWN)
            throw new ImportException(415, "Unrecognised file. Expected an Excel statement (.xls / .xlsx) or an HDFC / Scapia / ICICI PDF statement.");

        List<PdfPage> pages = fmt == FormatDetector.Format.PDF ? extractPdf(bytes, password) : null;
        if (pages != null && cards.isScapia(pages)) return detail(userId, cards.uploadScapia(userId, fileName, pages, selectedAccountId, sha));   // Scapia card: PDF only
        if (pages != null && cards.isIcici(pages)) return detail(userId, cards.uploadIcici(userId, fileName, bytes, password, selectedAccountId, sha));   // ICICI card: PDF read by OCR
        ParsedStatement st = pages != null ? parsePdf(pages) : parseWorkbook(bytes, password);
        if (st.rows().isEmpty()) throw new ImportException(422, "No transactions found in the statement.");
        UploadLimits.requireWithinRowLimit(st.rows().size());

        long accountId = resolveAccount(userId, st, selectedAccountId);
        List<StatementValidator.Check> checks = StatementValidator.validate(st);

        List<Map<String, Object>> rows = new ArrayList<>();
        int flagged = 0, dup = 0;
        ImportClassifier.Session classifierSession = classifier.session(userId);   // rules, bills and edit history read once for the whole file
        List<String> keys = new ArrayList<>(st.rows().size());
        for (ParsedRow r : st.rows()) keys.add(DedupeKeys.of(accountId, r, DedupeKeys.narrationFor(st.bank(), r.rawDescription())));
        Map<String, String> stored = ExistingKeys.narrations(jdbc, accountId, keys);   // one batched lookup for the whole file
        int rowIndex = 0;
        for (ParsedRow r : st.rows()) {
            String key = keys.get(rowIndex++);
            // a key match is still a duplicate (skipped at commit), but if the stored narration differs it is flagged for a look
            boolean isDup = stored.containsKey(key);
            String existingNarration = stored.get(key);
            boolean narrationDiffers = isDup && !DedupeKeys.narrationFingerprint(existingNarration)
                    .equals(DedupeKeys.narrationFingerprint(r.rawDescription()));
            ImportClassifier.Suggestion suggestion = classifierSession.classify(
                    new RuleEngine.Facts(r.channel(), r.direction(), r.rawDescription(), r.counterpartyName(), r.amountPaise()),
                    st.bank(), r.counterpartyVpa());
            RuleEngine.Result c = suggestion.result();
            // a payment into (or out of) a PPF account whose statement was imported is linked to that holding straight away
            Long ppfHolding = c.investmentId() == null ? ppfReconciler.holdingForDescription(userId, r.rawDescription()) : null;
            if (ppfHolding != null) {
                Long cat = ppfReconciler.investmentCategoryId();
                c = new RuleEngine.Result("debit".equals(r.direction()) ? "investment" : "investment_redemption",
                        cat != null ? cat : c.categoryId(), false, ppfHolding);
            }
            // a credit naming one of your FDs, of at least its principal, is that FD coming back, not income
            Long maturedFd = c.investmentId() == null && "credit".equals(r.direction())
                    ? linker.maturedFd(userId, r.rawDescription(), r.amountPaise()) : null;
            if (maturedFd != null)
                c = new RuleEngine.Result("investment_redemption", ppfReconciler.investmentCategoryId(), false, maturedFd);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("txnDate", r.txnDate().toString());
            m.put("valueDate", r.valueDate() == null ? null : r.valueDate().toString());
            m.put("amountPaise", r.amountPaise());
            m.put("direction", r.direction());
            m.put("balanceAfterPaise", r.balanceAfterPaise());
            m.put("rawDescription", r.rawDescription());
            m.put("bankRef", r.bankRef());
            m.put("channel", r.channel());
            m.put("upiRrn", r.upiRrn());
            m.put("counterpartyName", r.counterpartyName());
            m.put("counterpartyVpa", r.counterpartyVpa());
            m.put("counterpartyBankIfsc", r.counterpartyBankIfsc());
            m.put("upiNote", r.upiNote());
            m.put("recurring", r.recurring());
            m.put("dedupeKey", key);
            m.put("duplicate", isDup);
            m.put("narrationDiffers", narrationDiffers);
            m.put("existingNarration", narrationDiffers ? existingNarration : null);
            m.put("txnType", c.txnType());
            m.put("categoryId", c.categoryId());
            m.put("investmentId", c.investmentId());   // holding set by a rule (e.g. transfers to a family member)
            m.put("needsReview", c.needsReview());
            m.put("suggestedBy", suggestion.source());
            rows.add(m);
            if (isDup) dup++; else if (c.needsReview()) flagged++;
        }

        String previewJson, checksJson;
        try { previewJson = om.writeValueAsString(rows); checksJson = om.writeValueAsString(checks); }
        catch (Exception e) { throw new IllegalStateException(e); }
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, period_from, period_to, " +
                 "opening_balance_paise, closing_balance_paise, stated_dr_count, stated_cr_count, stated_debits_paise, stated_credits_paise, " +
                 "rows_parsed, rows_duplicate, rows_flagged, parser_version, status, preview_json, error_details) " +
                 "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'previewed',?,?)")
                .params(accountId, st.bank(), fileName, sha, st.format(),
                        st.periodFrom() == null ? null : st.periodFrom().toString(),
                        st.periodTo() == null ? null : st.periodTo().toString(),
                        st.openingPaise(), st.closingPaise(), st.drCount(), st.crCount(), st.debitsPaise(), st.creditsPaise(),
                        rows.size(), dup, flagged, PARSER_VERSION, previewJson, checksJson).update();
        long id = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        return detail(userId, id);
    }

    public record ReparseRow(String txnDate, long amountPaise, String direction, String description) {}
    /** What parsing the retained original with today's parser would change for a committed import. Nothing is written. */
    public record ReparseDiff(long importId, String parserVersionThen, String parserVersionNow, int unchanged, List<ReparseRow> wouldAdd, List<ReparseRow> wouldRemove, boolean identical) {}

    /**
     * G-DATA-05: re-parse the retained source file of a committed bank import and show the difference against the stored rows,
     * so a parser fix can be judged before anything changes. To apply a difference, roll the import back and import the file again.
     */
    public ReparseDiff reparse(long userId, long importId, String password, StatementStore store) {
        if (!ownsImport(importId, userId)) throw new ImportException(404, "Import not found");
        Map<String, Object> imp = jdbc.sql("SELECT account_id, bank, file_sha256, parser_version, status FROM statement_imports WHERE id = ?")
                .param(importId).query().listOfRows().get(0);
        if (!"committed".equals(imp.get("status"))) throw new ImportException(409, "Only a committed import can be compared.");
        byte[] bytes = store.load(String.valueOf(imp.get("file_sha256")))
                .orElseThrow(() -> new ImportException(404, "The original file was not kept (turn on tracker.retain-statements before importing)."));
        FormatDetector.Format fmt = FormatDetector.detect(bytes);
        ParsedStatement st;
        try {
            if (fmt == FormatDetector.Format.PDF) {
                List<PdfPage> pages = extractPdf(bytes, password);
                if (cards.isScapia(pages) || cards.isIcici(pages)) throw new ImportException(422, "Card statements are not supported here yet.");
                st = parsePdf(pages);
            } else {
                st = parseWorkbook(bytes, password);
            }
        } catch (ImportException e) { throw e; }
        long accountId = ((Number) imp.get("account_id")).longValue();
        Map<String, ParsedRow> now = new LinkedHashMap<>();
        for (ParsedRow r : st.rows()) now.put(DedupeKeys.of(accountId, r, DedupeKeys.narrationFor(st.bank(), r.rawDescription())), r);
        Map<String, Map<String, Object>> then = new LinkedHashMap<>();
        for (Map<String, Object> t : jdbc.sql("SELECT dedupe_key, txn_date, amount_paise, direction, raw_description FROM transactions WHERE import_id = ? AND dedupe_key IS NOT NULL")
                .param(importId).query().listOfRows()) then.put((String) t.get("dedupe_key"), t);
        List<ReparseRow> add = new ArrayList<>(), remove = new ArrayList<>();
        int same = 0;
        for (var e : now.entrySet()) {
            if (then.containsKey(e.getKey())) same++;
            else if (add.size() < 50) add.add(new ReparseRow(e.getValue().txnDate().toString(), e.getValue().amountPaise(), e.getValue().direction(), e.getValue().rawDescription()));
        }
        for (var e : then.entrySet())
            if (!now.containsKey(e.getKey()) && remove.size() < 50)
                remove.add(new ReparseRow((String) e.getValue().get("txn_date"), ((Number) e.getValue().get("amount_paise")).longValue(),
                        (String) e.getValue().get("direction"), (String) e.getValue().get("raw_description")));
        boolean identical = now.size() == same && then.size() == same;
        return new ReparseDiff(importId, String.valueOf(imp.get("parser_version")), PARSER_VERSION, same, add, remove, identical);
    }

    private ParsedStatement parseWorkbook(byte[] bytes, String password) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes), password == null || password.isBlank() ? null : password)) {
            Sheet sh = wb.getSheetAt(0);
            UploadLimits.requireWithinRowLimit(sh.getLastRowNum());
            BankParser parser = parsers.stream().filter(p -> p.supports(sh)).findFirst()
                    .orElseThrow(() -> new ImportException(422, "Could not recognise this as an HDFC or SBI statement (table header not found)."));
            return parser.parse(sh);
        } catch (EncryptedDocumentException e) {
            throw new ImportException(422, "The file is password protected: password missing or wrong.");
        } catch (ImportException e) {
            throw e;
        } catch (Exception e) {
            throw new ImportException(422, "Could not read the file: " + e.getMessage());
        }
    }

    private List<PdfPage> extractPdf(byte[] bytes, String password) {
        try {
            return PdfExtractor.extract(bytes, password == null || password.isBlank() ? null : password);
        } catch (InvalidPasswordException e) {
            throw new ImportException(422, "The PDF is password protected: password missing or wrong.");
        } catch (Exception e) {
            throw new ImportException(422, "Could not read the PDF: " + e.getMessage());
        }
    }

    private ParsedStatement parsePdf(List<PdfPage> pages) {
        try {
            PdfBankParser parser = pdfParsers.stream().filter(p -> p.supports(pages)).findFirst()
                    .orElseThrow(() -> new ImportException(422, "Could not recognise this PDF as an HDFC statement (transaction table not found) " +
                            "or a Scapia card statement. For SBI use the Excel export."));
            return parser.parse(pages);
        } catch (ImportException e) {
            throw e;
        } catch (Exception e) {
            throw new ImportException(422, "Could not read the PDF: " + e.getMessage());
        }
    }

    private long resolveAccount(long userId, ParsedStatement st, Long selected) {
        String hash = st.accountNumber() == null ? null : DedupeKeys.sha256(st.accountNumber());
        String last4 = st.accountNumber() == null ? null : st.accountNumber().substring(Math.max(0, st.accountNumber().length() - 4));
        long uid = userId;
        if (selected != null && jdbc.sql("SELECT COUNT(*) FROM accounts WHERE id = ? AND user_id = ?").params(selected, uid).query(Long.class).single() == 0)
            throw new ImportException(404, "Account not found for this user.");
        Long found = null;
        if (hash != null) {
            found = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND institution = ? AND account_number_hash = ?")
                    .params(uid, st.bank(), hash).query(Long.class).optional().orElse(null);
            if (found == null) // seeded account that has not seen its statement yet: match on last 4 digits and claim it
                found = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND institution = ? AND account_number_hash IS NULL AND account_number_last4 = ?")
                        .params(uid, st.bank(), last4).query(Long.class).optional().orElse(null);
            if (found == null && selected != null) {
                Map<String, Object> sel = jdbc.sql("SELECT institution, account_number_hash FROM accounts WHERE id = ?").param(selected)
                        .query().listOfRows().stream().findFirst().orElse(null);
                if (sel != null && st.bank().equals(sel.get("institution")) && sel.get("account_number_hash") == null) found = selected;
            }
            if (found != null)
                jdbc.sql("UPDATE accounts SET account_number_hash = ?, account_number_last4 = ? WHERE id = ? AND account_number_hash IS NULL")
                        .params(hash, last4, found).update();
        }
        if (selected != null && found != null && !selected.equals(found))
            throw new ImportException(422, "This statement belongs to a different account than the one selected.");
        if (found == null && selected != null && hash == null) found = selected;
        if (found != null) return found;
        if (hash == null) throw new ImportException(422, "Account number not found in the statement; please select the account.");
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name, account_number_last4, account_number_hash) VALUES (?, ?, 'savings', ?, ?, ?)")
                .params(uid, st.bank(), st.bank() + " Savings ••" + last4, last4, hash).update();
        return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
    }

    // ------------------------------------------------------------------ preview read / edit

    public List<ImportHistoryRow> list(long userId) {
        List<ImportHistoryRow> out = new ArrayList<>(jdbc.sql("SELECT 'bank' AS kind, i.id, i.bank, i.file_name AS fileName, i.file_format AS fileFormat, i.period_from AS periodFrom, " +
                        "i.period_to AS periodTo, i.rows_parsed AS rowsParsed, i.rows_inserted AS rowsInserted, " +
                        "i.rows_duplicate AS rowsDuplicate, i.rows_flagged AS rowsFlagged, i.status, i.created_at AS createdAt, " +
                        "i.committed_at AS committedAt, a.display_name AS account FROM statement_imports i " +
                        "JOIN accounts a ON a.id = i.account_id WHERE a.user_id = ? ORDER BY i.id DESC").param(userId).query(ImportHistoryRow.class).list());
        out.addAll(ppf.list(userId));
        out.sort(Comparator.comparing((ImportHistoryRow r) -> String.valueOf(r.createdAt())).reversed());
        return out;
    }

    public BankImportPreview detail(long userId, long id) {
        Map<String, Object> imp = jdbc.sql("SELECT i.id, i.account_id AS accountId, a.display_name AS account, i.bank, i.file_name AS fileName, " +
                        "i.file_format AS fileFormat, i.period_from AS periodFrom, i.period_to AS periodTo, " +
                        "i.opening_balance_paise AS openingPaise, i.closing_balance_paise AS closingPaise, i.rows_parsed AS rowsParsed, " +
                        "i.rows_inserted AS rowsInserted, i.rows_duplicate AS rowsDuplicate, i.rows_flagged AS rowsFlagged, " +
                        "i.status, i.preview_json, i.error_details, i.card_meta_json FROM statement_imports i JOIN accounts a ON a.id = i.account_id WHERE i.id = ? AND a.user_id = ?")
                .params(id, userId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "Import not found"));
        try {
            List<ImportRow> rows = imp.get("preview_json") == null ? List.of() : om.readValue((String) imp.get("preview_json"), new TypeReference<List<ImportRow>>() {});
            List<StatementValidator.Check> checks = imp.get("error_details") == null ? List.of()
                    : om.readValue((String) imp.get("error_details"), new TypeReference<List<StatementValidator.Check>>() {});
            ImportCardMeta cardMeta = imp.get("card_meta_json") == null ? null : om.readValue((String) imp.get("card_meta_json"), ImportCardMeta.class);
            return new BankImportPreview("bank", ((Number) imp.get("id")).longValue(), ((Number) imp.get("accountId")).longValue(), (String) imp.get("account"),
                    (String) imp.get("bank"), (String) imp.get("fileName"), (String) imp.get("fileFormat"), (String) imp.get("periodFrom"), (String) imp.get("periodTo"),
                    asLong(imp.get("openingPaise")), asLong(imp.get("closingPaise")), asInt(imp.get("rowsParsed")), asInt(imp.get("rowsInserted")),
                    asInt(imp.get("rowsDuplicate")), asInt(imp.get("rowsFlagged")), (String) imp.get("status"), rows, checks, cardMeta, null);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static Long asLong(Object o) { return o == null ? null : ((Number) o).longValue(); }
    private static Integer asInt(Object o) { return o == null ? null : ((Number) o).intValue(); }

    /** Set description / category / type on one preview row (amounts stay read-only). */
    public ImportRow editRow(long userId, long id, int index, Map<String, Object> body) {
        for (String k : body.keySet())
            if (!EDITABLE.contains(k)) throw new ImportException(422, "Only description, categoryId and txnType can be edited; got: " + k);
        if (!ownsImport(id, userId)) throw new ImportException(404, "Import not found");
        return tx.execute(s -> {
            Map<String, Object> imp = jdbc.sql("SELECT status, preview_json FROM statement_imports WHERE id = ?").param(id).query().listOfRows()
                    .stream().findFirst().orElseThrow(() -> new ImportException(404, "Import not found"));
            if (!"previewed".equals(imp.get("status"))) throw new ImportException(409, "Import already committed");
            try {
                List<Map<String, Object>> rows = om.readValue((String) imp.get("preview_json"), new TypeReference<>() {});
                if (index < 0 || index >= rows.size()) throw new ImportException(404, "Row not found");
                Map<String, Object> row = rows.get(index);
                for (var e : body.entrySet()) {
                    if (e.getKey().equals("txnType")) TxnTypes.require(String.valueOf(e.getValue()));
                    row.put(e.getKey(), e.getValue());
                    @SuppressWarnings("unchecked")
                    List<String> ov = (List<String>) row.computeIfAbsent("overridden", k -> new ArrayList<String>());
                    if (!ov.contains(e.getKey())) ov.add(e.getKey());
                }
                // a holding set by a rule only makes sense while the row is still an investment / redemption
                if (body.containsKey("txnType") && !List.of("investment", "investment_redemption").contains(String.valueOf(body.get("txnType"))))
                    row.remove("investmentId");
                row.put("needsReview", false);
                jdbc.sql("UPDATE statement_imports SET preview_json = ? WHERE id = ?").params(om.writeValueAsString(rows), id).update();
                return om.convertValue(row, ImportRow.class);
            } catch (ImportException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }
        });
    }

    // ------------------------------------------------------------------ commit

    private boolean ownsImport(long importId, long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM statement_imports i JOIN accounts a ON a.id = i.account_id WHERE i.id = ? AND a.user_id = ?")
                .params(importId, userId).query(Long.class).single() > 0;
    }

    public ImportPreview commit(long userId, long id) {
        long uid = userId;
        if (!ownsImport(id, uid)) throw new ImportException(404, "Import not found");
        tx.executeWithoutResult(s -> {
            // conditional flip makes a double-clicked Commit run exactly once; any exception below rolls it back
            int n = jdbc.sql("UPDATE statement_imports SET status = 'committed', committed_at = ? WHERE id = ? AND status = 'previewed'")
                    .params(clock.instant().toString(), id).update();
            if (n == 0) throw new ImportException(409, "This import is not awaiting confirmation (already committed?).");

            Map<String, Object> imp = jdbc.sql("SELECT account_id, bank, preview_json, error_details, card_meta_json FROM statement_imports WHERE id = ?")
                    .param(id).query().listOfRows().get(0);
            long accountId = ((Number) imp.get("account_id")).longValue();
            String bank = (String) imp.get("bank");
            if (imp.get("preview_json") == null || imp.get("error_details") == null)
                throw new ImportException(409, "This import has no saved preview to commit; upload the file again.");
            try {
                List<Map<String, Object>> checks = om.readValue((String) imp.get("error_details"), new TypeReference<>() {});
                for (Map<String, Object> c : checks)
                    if (!Boolean.TRUE.equals(c.get("ok")))
                        throw new ImportException(422, "Validation failed (" + c.get("name") + ": " + c.get("detail") + "); nothing was imported.");
                List<Map<String, Object>> rows = om.readValue((String) imp.get("preview_json"), new TypeReference<>() {});
                int inserted = 0, dup = 0;
                if (imp.get("card_meta_json") != null) {
                    int[] res = cards.commit(id, accountId, rows, (String) imp.get("card_meta_json"));
                    inserted = res[0]; dup = res[1];
                    rows = List.of();   // the card rows are stored; the bank-row loop below has nothing left to do
                }
                for (Map<String, Object> r : rows) {
                    @SuppressWarnings("unchecked")
                    List<String> overridden = (List<String>) r.getOrDefault("overridden", List.of());
                    String name = (String) r.get("counterpartyName");
                    // recomputed, not read from the preview: keys stored by an older version may differ
                    Long balance = r.get("balanceAfterPaise") == null ? null : ((Number) r.get("balanceAfterPaise")).longValue();   // a statement without a running balance
                    String dedupeKey = DedupeKeys.of(accountId, (String) r.get("direction"), ((Number) r.get("amountPaise")).longValue(),
                            balance, (String) r.get("bankRef"), (String) r.get("txnDate"),
                            DedupeKeys.narrationFor(bank, (String) r.get("rawDescription")));
                    CounterpartyService.Resolved cp = counterparties.resolve(bank, name, (String) r.get("counterpartyVpa"), (String) r.get("counterpartyBankIfsc"));
                    int c = jdbc.sql("INSERT INTO transactions (account_id, source, import_id, txn_date, value_date, amount_paise, direction, " +
                            "balance_after_paise, raw_description, bank_ref, channel, upi_rrn, counterparty_name, counterparty_vpa, " +
                            "counterparty_bank_ifsc, upi_note, counterparty_id, counterparty_kind, txn_type, category_id, investment_id, needs_review, " +
                            "is_recurring, description, user_overridden_fields, dedupe_key) " +
                            "VALUES (?, 'bank_import', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                            "ON CONFLICT (account_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING")
                            .params(accountId, id, r.get("txnDate"), r.get("valueDate"), r.get("amountPaise"), r.get("direction"),
                                    r.get("balanceAfterPaise"), r.get("rawDescription"), r.get("bankRef"), r.get("channel"), r.get("upiRrn"),
                                    name, r.get("counterpartyVpa"), r.get("counterpartyBankIfsc"), r.get("upiNote"),
                                    cp.id(), cp.kind(), r.get("txnType"), r.get("categoryId"), r.get("investmentId"),
                                    Boolean.TRUE.equals(r.get("needsReview")) ? 1 : 0,
                                    Boolean.TRUE.equals(r.get("recurring")) ? 1 : 0,
                                    r.get("description"), om.writeValueAsString(overridden), dedupeKey).update();
                    if (c == 1) inserted++; else dup++;
                }
                jdbc.sql("UPDATE statement_imports SET rows_inserted = ?, rows_duplicate = ? WHERE id = ?").params(inserted, dup, id).update();
                log.info("Import {} committed: {} new rows, {} already present", id, inserted, dup);
            } catch (ImportException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }

            long matchStart = System.nanoTime();
            matcher.run(uid);   // idempotent; also links legs that arrive in a later statement
            linker.run(uid);
            ppfReconciler.run(uid);   // bank side of PPF deposits that arrived in this statement
            cardPayments.run(uid);    // link savings-account card-bill payments to the card statements
            bills.run(uid);           // tie the new debits to their bills (after the steps above settle each row's type)
            log.info("Import {}: matching and linking took {} ms", id, (System.nanoTime() - matchStart) / 1_000_000);
        });
        return detail(userId, id);
    }
}
