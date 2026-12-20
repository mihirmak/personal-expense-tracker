package com.mihir.expenses.cards;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.classify.CounterpartyService;
import com.mihir.expenses.classify.ImportClassifier;
import com.mihir.expenses.classify.RuleEngine;
import com.mihir.expenses.importers.DedupeKeys;
import com.mihir.expenses.importers.ExistingKeys;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import com.mihir.expenses.importers.StatementValidator;
import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.importers.pdf.IciciCardPdfParser;
import com.mihir.expenses.importers.pdf.PdfPage;
import com.mihir.expenses.importers.pdf.ScapiaCardPdfParser;
import java.io.ByteArrayInputStream;
import java.util.*;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Credit-card statements. Upload builds the same kind of preview a bank statement gets (rows, checks, editable type /
 * category); commit stores the rows as ordinary transactions of a credit-card account plus one card_statements row.
 * ImportService calls into this for the shared statement_imports bookkeeping.
 * Two issuers: HDFC (.xls) and Scapia (.pdf); only the parsing differs.
 */
@Service
public class CardImportService {
    /** {@code bank} is the account's institution and the import's bank. */
    private record Issuer(String bank, String cardName, String parserVersion) {}
    private static final Issuer HDFC = new Issuer("HDFC", "HDFC Credit Card", "card-1");
    private static final Issuer SCAPIA = new Issuer("SCAPIA", "Scapia Credit Card", "scapia-1");
    private static final Issuer ICICI = new Issuer("ICICI", "ICICI Credit Card", "icici-1");
    /**
     * HDFC prints the total due rounded to whole rupees, and a Scapia summary can differ from the sum of its own lines by a paisa or two,
     * so the statement's own arithmetic is allowed ₹1 of slack.
     */
    static final long ROUNDING_PAISE = 100;

    private final JdbcClient jdbc;
    private final ObjectMapper om;
    private final RuleEngine rules;
    private final CounterpartyService counterparties;
    private final ImportClassifier classifier;
    private final CardXlsParser parser = new CardXlsParser();
    private final ScapiaCardPdfParser scapiaParser = new ScapiaCardPdfParser();
    private final IciciCardPdfParser iciciParser = new IciciCardPdfParser();

    public CardImportService(JdbcClient jdbc, ObjectMapper om, RuleEngine rules, CounterpartyService counterparties,
                             ImportClassifier classifier) {
        this.jdbc = jdbc; this.om = om; this.rules = rules; this.counterparties = counterparties; this.classifier = classifier;
    }

    /** Builds the preview of an HDFC export and returns the new statement_imports id. */
    public long upload(long userId, String fileName, byte[] bytes, String password, Long selectedAccountId, String sha) {
        CardXlsParser.Statement st;
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes), password == null || password.isBlank() ? null : password)) {
            Sheet sh = wb.getSheetAt(0);
            st = parser.parse(sh);
        } catch (EncryptedDocumentException e) {
            throw new ImportException(422, "The file is password protected: password missing or wrong.");
        } catch (ImportException e) {
            throw e;
        } catch (Exception e) {
            throw new ImportException(422, "Could not read the card statement: " + e.getMessage());
        }
        String format = bytes.length > 1 && bytes[0] == 'P' && bytes[1] == 'K' ? "xlsx" : "xls";
        return preview(userId, HDFC, st, format, fileName, selectedAccountId, sha);
    }

    public boolean isScapia(List<PdfPage> pages) { return scapiaParser.supports(pages); }

    /** Builds the preview of a Scapia PDF (already extracted, and decrypted if needed). */
    public long uploadScapia(long userId, String fileName, List<PdfPage> pages, Long selectedAccountId, String sha) {
        CardXlsParser.Statement st;
        try { st = scapiaParser.parse(pages); }
        catch (ImportException e) { throw e; }
        catch (Exception e) { throw new ImportException(422, "Could not read the Scapia statement: " + e.getMessage()); }
        return preview(userId, SCAPIA, st, "pdf", fileName, selectedAccountId, sha);
    }

    public boolean isIcici(List<PdfPage> pages) { return iciciParser.supports(pages); }

    /**
     * Builds the preview of an ICICI PDF. The statement is consolidated over all the cards on the account and is paid as
     * one bill, so it is imported as one card account (named after the first card); other cards' rows keep their card in "cardholder".
     */
    public long uploadIcici(long userId, String fileName, byte[] bytes, String password, Long selectedAccountId, String sha) {
        CardXlsParser.Statement st;
        try { st = iciciParser.parse(bytes, password); }
        catch (ImportException e) { throw e; }
        catch (Exception e) { throw new ImportException(422, "Could not read the ICICI statement: " + e.getMessage()); }
        return preview(userId, ICICI, st, "pdf", fileName, selectedAccountId, sha);
    }

    private long preview(long userId, Issuer issuer, CardXlsParser.Statement st, String format, String fileName, Long selectedAccountId, String sha) {
        if (st.rows.isEmpty()) throw new ImportException(422, "No transactions found in the statement.");

        long accountId = resolveCardAccount(userId, issuer, st, selectedAccountId);
        if (jdbc.sql("SELECT COUNT(*) FROM card_statements WHERE account_id = ? AND statement_date = ?")
                .params(accountId, st.statementDate.toString()).query(Long.class).single() > 0)
            throw new ImportException(409, "The " + st.statementDate + " statement of card ••" + st.last4 + " is already imported.");

        List<StatementValidator.Check> checks = checks(st);
        long uid = userId;
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        int dup = 0, flagged = 0;
        String periodFrom = null;
        ImportClassifier.Session classifierSession = classifier.session(uid);
        List<String> keys = new ArrayList<>(st.rows.size());
        for (CardXlsParser.CardRow r : st.rows) {
            String base = accountId + "|card|" + r.direction + "|" + r.amountPaise + "|" + r.date + "|" + r.time + "|" + DedupeKeys.narrationFingerprint(r.description);
            int ord = seen.merge(base, 1, Integer::sum);   // two identical lines in the same minute stay distinct
            keys.add(DedupeKeys.sha256(base + "|" + ord));
        }
        Map<String, String> stored = ExistingKeys.narrations(jdbc, accountId, keys);   // one batched lookup for the whole file
        int rowIndex = 0;
        for (CardXlsParser.CardRow r : st.rows) {
            String key = keys.get(rowIndex++);
            boolean isDup = stored.containsKey(key);
            String name = merchant(r.description);
            ImportClassifier.Suggestion suggestion = classify(classifierSession, r, name, issuer.bank());
            RuleEngine.Result c = suggestion.result();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("txnDate", r.date.toString());
            m.put("time", r.time);
            m.put("valueDate", null);
            m.put("amountPaise", r.amountPaise);
            m.put("direction", r.direction);
            m.put("balanceAfterPaise", null);
            m.put("rawDescription", r.description);
            m.put("bankRef", null);
            m.put("channel", "OTHER");
            m.put("upiRrn", null);
            m.put("counterpartyName", name);
            m.put("counterpartyVpa", null);
            m.put("counterpartyBankIfsc", null);
            m.put("upiNote", null);
            m.put("cardholder", r.cardholder);
            m.put("recurring", false);
            m.put("dedupeKey", key);
            m.put("duplicate", isDup);
            m.put("narrationDiffers", false);
            m.put("existingNarration", null);
            m.put("txnType", c.txnType());
            m.put("categoryId", c.categoryId());
            m.put("investmentId", c.investmentId());
            m.put("needsReview", c.needsReview());
            m.put("suggestedBy", suggestion.source());
            rows.add(m);
            if (isDup) dup++; else if (c.needsReview()) flagged++;
            if (periodFrom == null || r.date.toString().compareTo(periodFrom) < 0) periodFrom = r.date.toString();
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("cardMasked", st.cardMasked);
        meta.put("last4", st.last4);
        meta.put("statementDate", st.statementDate.toString());
        meta.put("dueDate", st.dueDate == null ? null : st.dueDate.toString());
        meta.put("openingPaise", st.openingPaise);
        meta.put("creditsPaise", st.creditsPaise);
        meta.put("purchasesPaise", st.purchasesPaise);
        meta.put("financePaise", st.financePaise);
        meta.put("totalDuePaise", st.totalDuePaise);
        meta.put("calcDuePaise", st.calcDuePaise());
        meta.put("minDuePaise", st.minDuePaise);
        meta.put("creditLimitPaise", st.creditLimitPaise);
        String previewJson, checksJson, metaJson;
        try { previewJson = om.writeValueAsString(rows); checksJson = om.writeValueAsString(checks); metaJson = om.writeValueAsString(meta); }
        catch (Exception e) { throw new IllegalStateException(e); }
        jdbc.sql("INSERT INTO statement_imports (account_id, bank, file_name, file_sha256, file_format, period_from, period_to, " +
                 "opening_balance_paise, closing_balance_paise, rows_parsed, rows_duplicate, rows_flagged, parser_version, status, " +
                 "preview_json, error_details, card_meta_json) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'previewed',?,?,?)")
                .params(accountId, issuer.bank(), fileName, sha, format, periodFrom, st.statementDate.toString(),
                        st.openingPaise, st.totalDuePaise, rows.size(), dup, flagged, issuer.parserVersion(), previewJson, checksJson, metaJson).update();
        return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
    }

    /** The statement's own arithmetic; any failed check blocks the commit (same rule as bank statements). */
    static List<StatementValidator.Check> checks(CardXlsParser.Statement st) {
        long dr = 0, cr = 0;
        for (CardXlsParser.CardRow r : st.rows) { if (r.direction.equals("debit")) dr += r.amountPaise; else cr += r.amountPaise; }
        // HDFC lists matching "PRINCIPAL DEBIT / CREDIT ADJ" pairs but may leave them out of both summary totals
        long adjDr = adjustments(st, "debit"), adjCr = adjustments(st, "credit");
        long adj = adjDr == adjCr ? adjDr : 0;   // only pairs that cancel out may be left out
        if (adj > 0 && Math.abs(cr - adj - st.creditsPaise) <= ROUNDING_PAISE) { dr -= adj; cr -= adj; }
        List<StatementValidator.Check> out = new ArrayList<>();
        // finance charges are either listed as rows or only summarised, so both readings of "purchases / debits" are accepted
        boolean debitsOk = Math.abs(dr - st.purchasesPaise) <= ROUNDING_PAISE
                || Math.abs(dr - st.purchasesPaise - st.financePaise) <= ROUNDING_PAISE;
        out.add(new StatementValidator.Check("Total purchases / debits", debitsOk,
                "statement " + Money.format(st.purchasesPaise) + " / parsed " + Money.format(dr)));
        out.add(new StatementValidator.Check("Total payments / credits", Math.abs(cr - st.creditsPaise) <= ROUNDING_PAISE,
                "statement " + Money.format(st.creditsPaise) + " / parsed " + Money.format(cr)));
        long diff = Math.abs(st.calcDuePaise() - st.totalDuePaise);
        out.add(new StatementValidator.Check("Opening - credits + purchases = total due (within ₹1 rounding)", diff <= ROUNDING_PAISE,
                "calculated " + Money.format(st.calcDuePaise()) + " / statement " + Money.format(st.totalDuePaise)));
        return out;
    }

    private static long adjustments(CardXlsParser.Statement st, String direction) {
        String prefix = "PRINCIPAL " + direction.toUpperCase(Locale.ROOT) + " ADJ";
        return st.rows.stream().filter(r -> r.direction.equals(direction) && r.description.toUpperCase(Locale.ROOT).startsWith(prefix))
                .mapToLong(r -> r.amountPaise).sum();
    }

    /** Rules first for purchases (so your own rules apply); the card's payment and credit rows are recognised here. */
    private ImportClassifier.Suggestion classify(ImportClassifier.Session session, CardXlsParser.CardRow r, String name, String bank) {
        String up = r.description.toUpperCase();
        if (r.direction.equals("credit")) {
            if (isBillPayment(r.description))
                return ImportClassifier.Suggestion.rule(new RuleEngine.Result("cc_payment", rules.categoryId("Card bill"), false, null));
            boolean cashback = up.contains("CASHBACK");
            return ImportClassifier.Suggestion.rule(new RuleEngine.Result("refund", rules.categoryId("Refund"), !cashback, null));
        }
        ImportClassifier.Suggestion s = session.classify(new RuleEngine.Facts("OTHER", "debit", r.description, name, r.amountPaise),
                bank + "_CARD", null);
        RuleEngine.Result c = s.result();
        // RuleEngine flags every uncategorised OTHER-channel row; on a card that would flag every purchase
        return new ImportClassifier.Suggestion(
                new RuleEngine.Result(c.txnType(), c.categoryId(), c.needsReview() && c.categoryId() != null, c.investmentId()), s.source());
    }

    /**
     * Whether a card credit is a bill payment rather than a refund. HDFC has worded this several ways over the years.
     * Spaces are ignored because the export breaks words ("Netbanking Funds Trans fer").
     */
    static boolean isBillPayment(String description) {
        String s = description.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
        return s.startsWith("CREDITCARDPAYMENT") || s.startsWith("BILLPAYMENT") || s.contains("PAYMENTRECEIVED")
                || s.startsWith("NETBANKINGFUNDSTRANSFER") || s.contains("PYMTRECD") || s.startsWith("BPPYCCPAYMENT");
    }

    /** "PYU*Swiggy Food Bangalore" -> "Swiggy Food Bangalore"; "WWW SWIGGY IN BANGALORE" -> "SWIGGY IN BANGALORE". */
    static String merchant(String description) {
        String s = description.replaceAll("^[A-Za-z]{2,5}\\*", "").replaceAll("(?i)^WWW\\s+", "").replaceAll("\\s{2,}", " ").trim();
        if (isBillPayment(s)) return null;
        return s.isEmpty() ? null : s;
    }

    private long resolveCardAccount(long userId, Issuer issuer, CardXlsParser.Statement st, Long selected) {
        long uid = userId;
        String bank = issuer.bank();
        String hash = DedupeKeys.sha256(bank + "|CARD|" + st.cardMasked);
        // an account picked by hand must be this user's card of the same issuer (or one that hasn't seen any statement yet)
        if (selected != null && jdbc.sql("SELECT COUNT(*) FROM accounts WHERE id = ? AND user_id = ? AND kind = 'credit_card' " +
                "AND (upper(institution) = ? OR account_number_hash IS NULL)").params(selected, uid, bank).query(Long.class).single() == 0)
            throw new ImportException(404, issuer.cardName() + " account not found for this user.");
        Long found = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND upper(institution) = ? AND kind = 'credit_card' AND account_number_hash = ?")
                .params(uid, bank, hash).query(Long.class).optional().orElse(null);
        if (found == null)   // a card account made by hand that hasn't seen its statement yet: match on the last 4 digits and claim it
            found = jdbc.sql("SELECT id FROM accounts WHERE user_id = ? AND upper(institution) = ? AND kind = 'credit_card' AND account_number_hash IS NULL AND account_number_last4 = ?")
                    .params(uid, bank, st.last4).query(Long.class).optional().orElse(null);
        if (found == null && selected != null) found = selected;
        if (found != null) {
            jdbc.sql("UPDATE accounts SET institution = ?, account_number_hash = ?, account_number_last4 = ? WHERE id = ? AND account_number_hash IS NULL")
                    .params(bank, hash, st.last4, found).update();
            return found;
        }
        jdbc.sql("INSERT INTO accounts (user_id, institution, kind, display_name, account_number_last4, account_number_hash) VALUES (?, ?, 'credit_card', ?, ?, ?)")
                .params(uid, bank, issuer.cardName() + " ••" + st.last4, st.last4, hash).update();
        return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
    }

    /** Called inside ImportService.commit's transaction. Returns {inserted, duplicates}. */
    @SuppressWarnings("unchecked")
    public int[] commit(long importId, long accountId, List<Map<String, Object>> rows, String metaJson) throws Exception {
        Map<String, Object> meta = om.readValue(metaJson, Map.class);
        jdbc.sql("INSERT INTO card_statements (import_id, account_id, statement_date, due_date, opening_paise, credits_paise, purchases_paise, " +
                 "finance_paise, total_due_paise, calc_due_paise, min_due_paise, credit_limit_paise) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")
                .params(importId, accountId, meta.get("statementDate"), meta.get("dueDate"), meta.get("openingPaise"), meta.get("creditsPaise"),
                        meta.get("purchasesPaise"), meta.get("financePaise"), meta.get("totalDuePaise"), meta.get("calcDuePaise"),
                        meta.get("minDuePaise"), meta.get("creditLimitPaise")).update();
        long statementId = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        String bank = jdbc.sql("SELECT bank FROM statement_imports WHERE id = ?").param(importId).query(String.class).single();
        int inserted = 0, dup = 0;
        for (Map<String, Object> r : rows) {
            List<String> overridden = (List<String>) r.getOrDefault("overridden", List.of());
            String name = (String) r.get("counterpartyName");
            CounterpartyService.Resolved cp = counterparties.resolve(bank + "_CARD", name, null, null);
            int c = jdbc.sql("INSERT INTO transactions (account_id, source, import_id, txn_date, amount_paise, direction, raw_description, channel, " +
                    "counterparty_name, counterparty_id, counterparty_kind, txn_type, category_id, investment_id, needs_review, description, " +
                    "user_overridden_fields, dedupe_key, card_statement_id) " +
                    "VALUES (?, 'bank_import', ?, ?, ?, ?, ?, 'OTHER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT (account_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING")
                    .params(accountId, importId, r.get("txnDate"), r.get("amountPaise"), r.get("direction"), r.get("rawDescription"),
                            name, cp.id(), name == null ? null : (cp.kind() == null ? "merchant" : cp.kind()), r.get("txnType"), r.get("categoryId"), r.get("investmentId"),
                            Boolean.TRUE.equals(r.get("needsReview")) ? 1 : 0, r.get("description"),
                            om.writeValueAsString(overridden), r.get("dedupeKey"), statementId).update();
            if (c == 1) inserted++; else dup++;
        }
        return new int[] {inserted, dup};
    }
}
