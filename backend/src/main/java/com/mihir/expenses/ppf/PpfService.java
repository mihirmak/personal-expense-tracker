package com.mihir.expenses.ppf;

import java.time.Clock;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.importers.DedupeKeys;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.ImportViews.*;
import com.mihir.expenses.importers.Money;
import com.mihir.expenses.importers.StatementValidator;
import com.mihir.expenses.importers.excel.PpfXlsxParser;
import com.mihir.expenses.ppf.PpfViews.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.apache.poi.ss.usermodel.Sheet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PPF statement import (preview → commit, idempotent) and the PPF view of a holding: ledger, financial-year
 * summary, interest checks and reconciliation with the bank rows.
 */
@Service
public class PpfService {
    static final String PARSER_VERSION = "1";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper om;
    private final PpfReconciler reconciler;

    private final Clock clock;

    public PpfService(JdbcClient jdbc, TransactionTemplate tx, ObjectMapper om, PpfReconciler reconciler, Clock clock) {
        this.clock = clock;
        this.jdbc = jdbc; this.tx = tx; this.om = om; this.reconciler = reconciler;
    }

    // ------------------------------------------------------------------ import

    /** Called by the import upload once the workbook is known to be a PPF statement. */
    public PpfImportPreview upload(long userId, String fileName, byte[] bytes, Sheet sheet) {
        long uid = userId;
        String sha = DedupeKeys.sha256(bytes);
        Map<String, Object> existing = jdbc.sql("SELECT id, user_id FROM ppf_imports WHERE file_sha256 = ?").param(sha)
                .query().listOfRows().stream().findFirst().orElse(null);
        if (existing != null) {
            if (((Number) existing.get("user_id")).longValue() != uid)
                throw new ImportException(409, "This exact file was already imported under another user.");
            return detail(userId, ((Number) existing.get("id")).longValue()).withAlreadyImported(true);
        }

        PpfStatement p = new PpfXlsxParser().parse(sheet);
        if (p.entries().isEmpty()) throw new ImportException(422, "No rows found in the PPF statement.");
        List<StatementValidator.Check> checks = new ArrayList<>(StatementValidator.validate(p.statement()));
        if (p.clearBalancePaise() != null) {
            long last = p.entries().get(p.entries().size() - 1).balanceAfterPaise();
            checks.add(new StatementValidator.Check("Clear balance (header)", p.clearBalancePaise() == last,
                    "header " + Money.format(p.clearBalancePaise()) + " / last row " + Money.format(last)));
        }

        Long holding = pickHolding(uid, p.accountNumber());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PpfStatement.Entry e : p.entries()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", e.date().toString());
            m.put("kind", e.kind());
            m.put("direction", e.direction());
            m.put("amountPaise", e.amountPaise());
            m.put("balanceAfterPaise", e.balanceAfterPaise());
            m.put("rawDescription", e.rawDescription());
            m.put("bankRef", e.bankRef());
            m.put("sourceChannel", e.sourceChannel());
            m.put("sourceRef", e.sourceRef());
            m.put("sourceBank", e.sourceBank());
            m.put("sourceAccountLast4", e.sourceAccountLast4());
            rows.add(m);
        }
        int dup = markDuplicates(holding, rows);

        String acct = p.accountNumber();
        try {
            jdbc.sql("INSERT INTO ppf_imports (user_id, investment_id, file_name, file_sha256, account_number_hash, account_number_last4, statement_date, " +
                     "period_from, period_to, open_date, interest_rate_bps, clear_balance_paise, closing_balance_paise, rows_parsed, rows_duplicate, " +
                     "parser_version, status, preview_json, checks_json) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'previewed',?,?)")
                    .params(uid, holding, fileName, sha, DedupeKeys.sha256(acct), last4(acct), str(p.statementDate()),
                            str(p.statement().periodFrom()), str(p.statement().periodTo()), str(p.openDate()), p.interestRateBps(),
                            p.clearBalancePaise(), p.statement().closingPaise(), rows.size(), dup, PARSER_VERSION,
                            om.writeValueAsString(rows), om.writeValueAsString(checks)).update();
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
        return detail(userId, jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single());
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }
    private static String last4(String acct) { return acct.substring(Math.max(0, acct.length() - 4)); }

    /**
     * Which existing holding this PPF account belongs to: the one already carrying its number; else the holding your bank
     * rows that mention the account number are linked to (e.g. "WDL TFR ... 0012345678901"); else the holding a rule for
     * that number sets; else the only unnumbered PPF holding. Null = none found (the preview asks; commit then creates one).
     */
    private Long pickHolding(long uid, String acct) {
        Long h = holdingForHash(uid, DedupeKeys.sha256(acct), last4(acct));
        if (h != null) return h;
        String digits = acct.replaceFirst("^0+", "");
        h = jdbc.sql("""
            SELECT t.investment_id FROM transactions t JOIN accounts a ON a.id = t.account_id JOIN investments i ON i.id = t.investment_id
            WHERE a.user_id = ? AND i.user_id = ? AND t.deleted_at IS NULL AND instr(t.raw_description, ?) > 0
            GROUP BY t.investment_id ORDER BY COUNT(*) DESC LIMIT 1""").params(uid, uid, digits).query(Long.class).optional().orElse(null);
        if (h != null) return h;
        h = jdbc.sql("""
            SELECT r.set_investment_id FROM categorization_rules r JOIN investments i ON i.id = r.set_investment_id
            WHERE i.user_id = ? AND instr(r.match_json, ?) > 0 ORDER BY r.id LIMIT 1""").params(uid, digits).query(Long.class).optional().orElse(null);
        return h != null ? h : onlyUnclaimedPpf(uid, last4(acct));
    }

    /** Marks preview rows already in the holding's ledger; returns how many. */
    private int markDuplicates(Long holding, List<Map<String, Object>> rows) {
        int dup = 0;
        for (Map<String, Object> m : rows) {
            boolean isDup = holding != null && jdbc.sql("SELECT COUNT(*) FROM ppf_entries WHERE investment_id = ? AND dedupe_key = ?")
                    .params(holding, dedupeKey(m)).query(Long.class).single() > 0;
            m.put("duplicate", isDup);
            if (isDup) dup++;
        }
        return dup;
    }

    /** Before commit: choose the holding the statement goes into (null = create a new one). */
    public PpfImportPreview setHolding(long userId, long id, Long holding) {
        Map<String, Object> imp = importRow(userId, id);
        if (!"previewed".equals(imp.get("status"))) throw new ImportException(409, "Import already committed");
        if (holding != null) requireOwn(userId, holding);
        try {
            List<Map<String, Object>> rows = om.readValue((String) imp.get("preview_json"), new TypeReference<>() {});
            int dup = markDuplicates(holding, rows);
            jdbc.sql("UPDATE ppf_imports SET investment_id = ?, preview_json = ?, rows_duplicate = ? WHERE id = ?")
                    .params(holding, om.writeValueAsString(rows), dup, id).update();
        } catch (ImportException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException(e); }
        return detail(userId, id);
    }

    /** Same row = same date, direction, amount and running balance; scoped to the holding by the table's UNIQUE constraint. */
    private static String dedupeKey(Map<String, Object> r) {
        return r.get("date") + "|" + r.get("direction") + "|" + r.get("amountPaise") + "|" + r.get("balanceAfterPaise");
    }

    private Map<String, Object> importRow(long userId, long id) {
        return jdbc.sql("SELECT * FROM ppf_imports WHERE id = ? AND user_id = ?").params(id, userId).query().listOfRows()
                .stream().findFirst().orElseThrow(() -> new ImportException(404, "PPF import not found"));
    }

    public PpfImportPreview detail(long userId, long id) {
        Map<String, Object> imp = importRow(userId, id);
        Long holding = asLong(imp.get("investment_id"));
        String holdingName = holding == null ? "New holding: SBI PPF ••" + imp.get("account_number_last4")
                : jdbc.sql("SELECT name FROM investments WHERE id = ?").param(holding).query(String.class).single();
        List<PpfHoldingOption> options = jdbc.sql("SELECT id, name, kind FROM investments WHERE user_id = ? AND kind NOT IN ('family') " +
                "ORDER BY CASE WHEN kind = 'ppf' THEN 0 ELSE 1 END, name").param(userId).query(PpfHoldingOption.class).list();
        try {
            List<PpfPreviewRow> rows = imp.get("preview_json") == null ? List.of()
                    : om.readValue((String) imp.get("preview_json"), new TypeReference<List<PpfPreviewRow>>() {});
            List<StatementValidator.Check> checks = imp.get("checks_json") == null ? List.of()
                    : om.readValue((String) imp.get("checks_json"), new TypeReference<List<StatementValidator.Check>>() {});
            return new PpfImportPreview("ppf", ((Number) imp.get("id")).longValue(), "SBI", (String) imp.get("file_name"), (String) imp.get("account_number_last4"),
                    (String) imp.get("statement_date"), (String) imp.get("period_from"), (String) imp.get("period_to"), (String) imp.get("open_date"),
                    asLong(imp.get("interest_rate_bps")), asLong(imp.get("closing_balance_paise")), asInt(imp.get("rows_parsed")), asInt(imp.get("rows_inserted")),
                    asInt(imp.get("rows_duplicate")), (String) imp.get("status"), holding, holdingName, options, rows, checks, null);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static Long asLong(Object o) { return o == null ? null : ((Number) o).longValue(); }
    private static Integer asInt(Object o) { return o == null ? null : ((Number) o).intValue(); }

    private Long holdingForHash(long uid, String hash, String last4) {
        return jdbc.sql("SELECT id FROM investments WHERE user_id = ? AND external_ref_hash = ?")
                .params(uid, hash).query(Long.class).optional().orElse(null);
    }

    private Long onlyUnclaimedPpf(long uid, String last4) {
        List<Long> unclaimed = jdbc.sql("SELECT id FROM investments WHERE user_id = ? AND kind = 'ppf' " +
                        "AND (external_ref_hash = '' OR external_ref_hash LIKE 'manual:%') AND (external_ref_last4 IS NULL OR external_ref_last4 = ?) " +
                        "AND id NOT IN (SELECT investment_id FROM ppf_entries)")
                .params(uid, last4).query(Long.class).list();
        return unclaimed.size() == 1 ? unclaimed.get(0) : null;
    }

    /** For the import history list. */
    public List<ImportHistoryRow> list(long userId) {
        return jdbc.sql("""
            SELECT 'ppf' AS kind, p.id, 'SBI' AS bank, p.file_name AS fileName, 'xlsx' AS fileFormat, p.period_from AS periodFrom,
                   p.period_to AS periodTo, p.rows_parsed AS rowsParsed, p.rows_inserted AS rowsInserted, p.rows_duplicate AS rowsDuplicate,
                   0 AS rowsFlagged, p.status, p.created_at AS createdAt, p.committed_at AS committedAt,
                   COALESCE(i.name, 'PPF ••' || p.account_number_last4) AS account
            FROM ppf_imports p LEFT JOIN investments i ON i.id = p.investment_id WHERE p.user_id = ? ORDER BY p.id DESC""")
                .param(userId).query(ImportHistoryRow.class).list();
    }

    public PpfImportPreview commit(long userId, long id) {
        long uid = userId;
        importRow(userId, id);   // ownership
        tx.executeWithoutResult(s -> {
            int n = jdbc.sql("UPDATE ppf_imports SET status = 'committed', committed_at = ? WHERE id = ? AND status = 'previewed'")
                    .params(clock.instant().toString(), id).update();
            if (n == 0) throw new ImportException(409, "This import is not awaiting confirmation (already committed?).");
            Map<String, Object> imp = importRow(userId, id);
            try {
                List<Map<String, Object>> checks = om.readValue((String) imp.get("checks_json"), new TypeReference<>() {});
                for (Map<String, Object> c : checks)
                    if (!Boolean.TRUE.equals(c.get("ok")))
                        throw new ImportException(422, "Validation failed (" + c.get("name") + ": " + c.get("detail") + "); nothing was imported.");
                String hash = (String) imp.get("account_number_hash"), last4 = (String) imp.get("account_number_last4");
                Long holding = imp.get("investment_id") == null ? null : Long.valueOf(((Number) imp.get("investment_id")).longValue());
                if (holding != null) requireOwn(userId, holding);
                Map<String, Object> other = jdbc.sql("SELECT id, name FROM investments WHERE user_id = ? AND external_ref_hash = ? AND id IS NOT ?")
                        .params(uid, hash, holding).query().listOfRows().stream().findFirst().orElse(null);
                if (other != null)
                    throw new ImportException(409, "This PPF account is already attached to holding \"" + other.get("name") + "\"; choose that holding.");
                if (holding == null) {
                    jdbc.sql("INSERT INTO investments (user_id, kind, institution, name, external_ref_hash, external_ref_last4, opened_on, source) " +
                             "VALUES (?, 'ppf', 'SBI', ?, ?, ?, ?, 'statement_summary')")
                            .params(uid, "SBI PPF ••" + last4, hash, last4, imp.get("open_date")).update();
                    holding = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
                } else {
                    String cur = jdbc.sql("SELECT external_ref_hash FROM investments WHERE id = ?").param(holding).query(String.class).single();
                    if (!cur.isEmpty() && !cur.startsWith("manual:") && !cur.equals(hash))
                        throw new ImportException(409, "That holding already belongs to another account number; choose another holding.");
                    jdbc.sql("UPDATE investments SET external_ref_hash = ?, external_ref_last4 = ? WHERE id = ?").params(hash, last4, holding).update();
                }
                LocalDate open = imp.get("open_date") == null ? null : LocalDate.parse((String) imp.get("open_date"));
                jdbc.sql("UPDATE investments SET opened_on = COALESCE(?, opened_on), interest_rate_bps = COALESCE(?, interest_rate_bps), " +
                         "maturity_date = COALESCE(?, maturity_date) WHERE id = ?")
                        .params(str(open), imp.get("interest_rate_bps"), str(PpfMath.maturity(open)), holding).update();

                List<Map<String, Object>> rows = om.readValue((String) imp.get("preview_json"), new TypeReference<>() {});
                int inserted = 0, dup = 0;
                for (Map<String, Object> r : rows) {
                    int c = jdbc.sql("INSERT INTO ppf_entries (investment_id, import_id, entry_date, kind, direction, amount_paise, balance_after_paise, " +
                                     "raw_description, bank_ref, source_channel, source_ref, source_bank, source_account_last4, dedupe_key) " +
                                     "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (investment_id, dedupe_key) DO NOTHING")
                            .params(holding, id, r.get("date"), r.get("kind"), r.get("direction"), r.get("amountPaise"), r.get("balanceAfterPaise"),
                                    r.get("rawDescription"), r.get("bankRef"), r.get("sourceChannel"), r.get("sourceRef"), r.get("sourceBank"),
                                    r.get("sourceAccountLast4"), dedupeKey(r)).update();
                    if (c == 1) inserted++; else dup++;
                }
                // the balance on the statement date is the holding's value on that date
                String asOf = imp.get("statement_date") != null ? (String) imp.get("statement_date") : (String) imp.get("period_to");
                Object value = imp.get("clear_balance_paise") != null ? imp.get("clear_balance_paise") : imp.get("closing_balance_paise");
                if (asOf != null && value != null)
                    jdbc.sql("INSERT INTO investment_valuations (investment_id, as_of_date, value_paise, source) VALUES (?, ?, ?, 'statement_summary') " +
                             "ON CONFLICT (investment_id, as_of_date, source) DO UPDATE SET value_paise = excluded.value_paise")
                            .params(holding, asOf, value).update();
                jdbc.sql("UPDATE ppf_imports SET investment_id = ?, rows_inserted = ?, rows_duplicate = ? WHERE id = ?")
                        .params(holding, inserted, dup, id).update();
            } catch (ImportException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }
            reconciler.run(uid);
        });
        return detail(userId, id);
    }

    // ------------------------------------------------------------------ the PPF view of a holding

    private void requireOwn(long userId, long holding) {
        if (jdbc.sql("SELECT COUNT(*) FROM investments WHERE id = ? AND user_id = ?").params(holding, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Holding not found");
    }

    private Map<String, Object> ownEntry(long userId, long entryId) {
        return jdbc.sql("SELECT e.* FROM ppf_entries e JOIN investments i ON i.id = e.investment_id WHERE e.id = ? AND i.user_id = ?")
                .params(entryId, userId).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "PPF entry not found"));
    }

    public PpfView view(long userId, long holding) {
        requireOwn(userId, holding);
        long uid = userId;
        reconciler.run(uid);
        List<Map<String, Object>> entries = jdbc.sql("SELECT * FROM ppf_entries WHERE investment_id = ? ORDER BY entry_date, id")
                .param(holding).query().listOfRows();
        Map<String, Object> last = jdbc.sql("""
            SELECT statement_date, period_to, open_date, interest_rate_bps FROM ppf_imports
            WHERE investment_id = ? AND status = 'committed' ORDER BY COALESCE(statement_date, period_to) DESC, id DESC LIMIT 1""")
                .param(holding).query().listOfRows().stream().findFirst().orElse(null);
        if (entries.isEmpty() || last == null) return new PpfView(!entries.isEmpty(), null, null, null, null, null, null);

        String asOfS = last.get("statement_date") != null ? (String) last.get("statement_date") : (String) last.get("period_to");
        LocalDate asOf = LocalDate.parse(asOfS);
        LocalDate open = last.get("open_date") == null ? null : LocalDate.parse((String) last.get("open_date"));
        Long rate = last.get("interest_rate_bps") == null ? null : ((Number) last.get("interest_rate_bps")).longValue();
        List<PpfMath.Row> rows = entries.stream().map(e -> new PpfMath.Row(LocalDate.parse((String) e.get("entry_date")), (String) e.get("kind"),
                (String) e.get("direction"), ((Number) e.get("amount_paise")).longValue(), ((Number) e.get("balance_after_paise")).longValue())).toList();
        PpfMath.Summary summary = PpfMath.summarize(rows, open, rate, asOf);

        // reconciliation: every deposit / withdrawal and its bank side
        Map<Long, PpfBankTxn> txns = new HashMap<>();
        List<Long> matchedIds = entries.stream().map(e -> e.get("matched_txn_id")).filter(Objects::nonNull).map(x -> ((Number) x).longValue()).toList();
        for (Long t : matchedIds)
            jdbc.sql("""
                SELECT t.id, substr(t.txn_date, 1, 10) AS txnDate, t.amount_paise AS amountPaise, t.txn_type AS txnType, t.investment_id AS investmentId,
                       t.deleted_at AS deletedAt, COALESCE(t.counterparty_name, t.description, t.raw_description) AS description, a.display_name AS account
                FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ?""").param(t).query(PpfBankTxn.class).list()
                    .forEach(r -> txns.put(t, r));
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<PpfLedgerRow> ledger = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            String status = null, expectType = null;
            PpfBankTxn bankTxn = null;
            List<PpfCandidate> candidates = null;
            if (!"interest".equals(e.get("kind"))) {
                Object mt = e.get("matched_txn_id");
                PpfBankTxn t = mt == null ? null : txns.get(((Number) mt).longValue());
                if (t != null && t.deletedAt() == null) {
                    bankTxn = t;
                    expectType = "credit".equals(e.get("direction")) ? "investment" : "investment_redemption";
                    boolean linked = t.investmentId() != null && t.investmentId() == holding && expectType.equals(t.txnType());
                    status = linked ? "matched" : "needs_link";
                } else {
                    List<PpfCandidate> c = reconciler.candidates(uid, e).stream().map(x -> om.convertValue(x, PpfCandidate.class)).toList();
                    if (!c.isEmpty()) { status = "choose"; candidates = c; }
                    else status = reconciler.bankCovered(uid, (String) e.get("entry_date"), (String) e.get("source_bank"), (String) e.get("source_account_last4"))
                            ? "no_bank_row" : "bank_not_imported";
                }
                counts.merge(status, 1, Integer::sum);
            }
            ledger.add(new PpfLedgerRow(((Number) e.get("id")).longValue(), (String) e.get("entry_date"), (String) e.get("kind"), (String) e.get("direction"),
                    ((Number) e.get("amount_paise")).longValue(), ((Number) e.get("balance_after_paise")).longValue(), (String) e.get("raw_description"),
                    (String) e.get("source_channel"), (String) e.get("source_bank"), (String) e.get("source_account_last4"), (String) e.get("match_method"),
                    ((Number) e.get("match_locked")).intValue() == 1, bankTxn, expectType, candidates, status));
        }

        // bank rows linked to this holding that no PPF row accounts for
        List<PpfBankOnlyRow> bankOnly = new ArrayList<>();
        for (Map<String, Object> b : jdbc.sql("""
            SELECT t.id, substr(t.txn_date, 1, 10) AS txnDate, t.amount_paise AS amountPaise, t.direction, t.txn_type AS txnType,
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS description, a.display_name AS account
            FROM transactions t JOIN accounts a ON a.id = t.account_id
            WHERE t.investment_id = ? AND t.deleted_at IS NULL AND t.txn_type IN ('investment','investment_redemption')
              AND NOT EXISTS (SELECT 1 FROM ppf_entries e WHERE e.matched_txn_id = t.id)
            ORDER BY t.txn_date""").param(holding).query().listOfRows()) {
            String st = String.valueOf(b.get("txnDate")).compareTo(asOfS) > 0 ? "after_statement" : "no_ppf_row";
            counts.merge(st, 1, Integer::sum);
            bankOnly.add(new PpfBankOnlyRow(((Number) b.get("id")).longValue(), (String) b.get("txnDate"), ((Number) b.get("amountPaise")).longValue(),
                    (String) b.get("direction"), (String) b.get("txnType"), (String) b.get("description"), (String) b.get("account"), st));
        }
        return new PpfView(true, asOfS, rate, summary, ledger, bankOnly, counts);
    }

    /** Link a PPF row to a bank row by hand. Same amount, opposite direction, user's own account. */
    public PpfOk link(long userId, long entryId, long txnId) {
        Map<String, Object> e = ownEntry(userId, entryId);
        if ("interest".equals(e.get("kind"))) throw new ImportException(422, "Interest is credited inside the PPF account; it has no bank row.");
        Map<String, Object> t = jdbc.sql("SELECT t.amount_paise, t.direction FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                                         "WHERE t.id = ? AND a.user_id = ? AND t.deleted_at IS NULL").params(txnId, userId)
                .query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
        String want = "credit".equals(e.get("direction")) ? "debit" : "credit";
        if (!want.equals(t.get("direction"))) throw new ImportException(422, "A PPF " + e.get("kind") + " pairs with a bank " + want + ".");
        if (((Number) t.get("amount_paise")).longValue() != ((Number) e.get("amount_paise")).longValue())
            throw new ImportException(422, "Amounts differ: PPF " + Money.format(((Number) e.get("amount_paise")).longValue()) +
                    ", bank " + Money.format(((Number) t.get("amount_paise")).longValue()) + ".");
        tx.executeWithoutResult(s -> {
            jdbc.sql("UPDATE ppf_entries SET matched_txn_id = NULL, match_method = NULL WHERE matched_txn_id = ? AND match_locked = 0 AND id <> ?")
                    .params(txnId, entryId).update();
            if (jdbc.sql("SELECT COUNT(*) FROM ppf_entries WHERE matched_txn_id = ? AND id <> ?").params(txnId, entryId).query(Long.class).single() > 0)
                throw new ImportException(409, "That bank row is already linked by hand to another PPF row; unlink it there first.");
            jdbc.sql("UPDATE ppf_entries SET matched_txn_id = ?, match_method = 'manual', match_locked = 1 WHERE id = ?").params(txnId, entryId).update();
        });
        return new PpfOk(true);
    }

    /** Unlink, and stop automatic matching for this row (until {@link #auto}). */
    public PpfOk unlink(long userId, long entryId) {
        ownEntry(userId, entryId);
        jdbc.sql("UPDATE ppf_entries SET matched_txn_id = NULL, match_method = NULL, match_locked = 1 WHERE id = ?").param(entryId).update();
        return new PpfOk(true);
    }

    /** Hand a row back to automatic matching. */
    public PpfOk auto(long userId, long entryId) {
        ownEntry(userId, entryId);
        jdbc.sql("UPDATE ppf_entries SET matched_txn_id = CASE WHEN match_method = 'manual' THEN NULL ELSE matched_txn_id END, " +
                 "match_method = CASE WHEN match_method = 'manual' THEN NULL ELSE match_method END, match_locked = 0 WHERE id = ?").param(entryId).update();
        reconciler.run(userId);
        return new PpfOk(true);
    }
}
