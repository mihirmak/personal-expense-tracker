package com.mihir.expenses.transactions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.classify.InvestmentLinker;
import com.mihir.expenses.classify.Overrides;
import com.mihir.expenses.classify.RedemptionPairing;
import com.mihir.expenses.classify.RuleEngine;
import com.mihir.expenses.classify.TransferMatcher;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import com.mihir.expenses.importers.TxnTypes;
import com.mihir.expenses.transactions.TransactionQueries.TransactionDetail;
import com.mihir.expenses.transactions.TransactionQueries.TransactionView;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Everything that changes a transaction: manual cash entries, hand edits, holding links, self-transfer links, review flags, deletes.
 * Takes the user id explicitly (no request context), so a background job or a test can call it directly.
 * A hand edit is recorded in the edit history and marked as user-set so rules and the linker never undo it.
 */
@Service
public class TransactionCommands {
    /** Fields a user may change on a bank-imported row (§2.3). Everything else is a bank fact. */
    static final Map<String, String> BANK_EDITABLE = Map.of("txnType", "txn_type", "description", "description", "categoryId", "category_id",
            "investmentId", "investment_id");
    static final Map<String, String> MANUAL_EDITABLE = Map.of("txnType", "txn_type", "description", "description", "categoryId", "category_id",
            "txnDate", "txn_date", "direction", "direction", "counterpartyName", "counterparty_name", "amount", "amount_paise",
            "investmentId", "investment_id");

    /** A manual cash entry. {@code clientRequestId} makes a retried request a no-op. Amount is text such as "120.50"; direction "paid" or "received". */
    public record CashEntry(String clientRequestId, String direction, String amount, String date, String txnType, String payee, String categoryId, String description) {}
    /** G-DATA-02: a row the bank statement is missing. accountId must be the caller's; reason is mandatory and kept as the review note. */
    public record MissingEntry(String clientRequestId, String accountId, String direction, String amount, String date, String txnType, String payee, String categoryId, String description, String reason) {}
    public record LinkInvestmentRequest(List<String> ids, String investmentId, String txnType) {}
    public record LinkResult(List<Long> updated, List<Long> missing, List<Long> notCounted) {}
    public record PeerRequest(String peerId) {}
    public record FlagRequest(String note) {}
    public record MatchResult(int paired, int stillUnpaired, List<TransactionView> unpaired) {}
    public record Deleted(long deleted) {}
    public record RuleCreated(long ruleId) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper om;
    private final RuleEngine rules;
    private final InvestmentLinker linker;
    private final TransferMatcher transfers;
    private final TransactionQueries queries;

    public TransactionCommands(JdbcClient jdbc, TransactionTemplate tx, ObjectMapper om, RuleEngine rules, InvestmentLinker linker,
                               TransferMatcher transfers, TransactionQueries queries) {
        this.jdbc = jdbc; this.tx = tx; this.om = om; this.rules = rules; this.linker = linker; this.transfers = transfers; this.queries = queries;
    }

    /** 404 unless the transaction belongs to the user (users never see or touch each other's rows). */
    private void requireOwn(long userId, long id) {
        if (jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND a.user_id = ?")
                .params(id, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Transaction not found");
    }

    private long cashAccountId(long userId) {
        return jdbc.sql("SELECT id FROM accounts WHERE kind = 'cash' AND user_id = ?").param(userId).query(Long.class).single();
    }

    // ---- cash entry (idempotent via client_request_id)
    public TransactionDetail addCash(long userId, CashEntry b) {
        String reqId = blank(b.clientRequestId());
        if (reqId == null) throw new IllegalArgumentException("clientRequestId is required");
        String dir = "received".equals(blank(b.direction())) || "credit".equals(blank(b.direction())) ? "credit" : "debit";
        Long paise = Money.parse(blank(b.amount()));
        if (paise == null || paise <= 0) throw new IllegalArgumentException("amount must be greater than zero");
        String date = LocalDate.parse(blank(b.date())).toString();
        String type = blank(b.txnType());
        if (type == null) type = dir.equals("credit") ? "income" : "expense";
        TxnTypes.require(type);
        Long cashId = cashAccountId(userId);
        Object cat = blank(b.categoryId()) == null ? null : Long.valueOf(blank(b.categoryId()));
        if (cat != null) requireUsableCategory(userId, (Long) cat);
        jdbc.sql("INSERT OR IGNORE INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, counterparty_name, " +
                 "txn_type, category_id, description, client_request_id) VALUES (?, 'manual', ?, ?, ?, 'CASH', ?, ?, ?, ?, ?)")
                .params(cashId, date, paise, dir, blank(b.payee()), type, cat, blank(b.description()), reqId).update();
        long id = jdbc.sql("SELECT id FROM transactions WHERE client_request_id = ?").param(reqId).query(Long.class).single();
        return queries.get(userId, id);
    }

    /** Adds a visibly manual, flagged row to a bank or card account; never touches imported rows. Idempotent through clientRequestId. */
    public TransactionDetail addMissing(long userId, MissingEntry b) {
        String reqId = blank(b.clientRequestId());
        if (reqId == null) throw new IllegalArgumentException("clientRequestId is required");
        String reason = blank(b.reason());
        if (reason == null) throw new IllegalArgumentException("reason is required: say why this row is missing from the statement");
        if (blank(b.accountId()) == null) throw new IllegalArgumentException("accountId is required");
        long accountId = Long.parseLong(blank(b.accountId()));
        if (jdbc.sql("SELECT COUNT(*) FROM accounts WHERE id = ? AND user_id = ?").params(accountId, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Account not found");
        String dir = "credit".equals(blank(b.direction())) ? "credit" : "debit";
        Long paise = Money.parse(blank(b.amount()));
        if (paise == null || paise <= 0) throw new IllegalArgumentException("amount must be greater than zero");
        String date = LocalDate.parse(blank(b.date())).toString();
        String type = blank(b.txnType());
        if (type == null) type = dir.equals("credit") ? "income" : "expense";
        TxnTypes.require(type);
        Object cat = blank(b.categoryId()) == null ? null : Long.valueOf(blank(b.categoryId()));
        if (cat != null) requireUsableCategory(userId, (Long) cat);
        jdbc.sql("INSERT OR IGNORE INTO transactions (account_id, source, txn_date, amount_paise, direction, channel, counterparty_name, " +
                 "txn_type, category_id, description, client_request_id, flagged_at, review_note) " +
                 "VALUES (?, 'manual', ?, ?, ?, 'OTHER', ?, ?, ?, ?, ?, strftime('%Y-%m-%dT%H:%M:%fZ','now'), ?)")
                .params(accountId, date, paise, dir, blank(b.payee()), type, cat, blank(b.description()), reqId, "Added by hand, missing from statement: " + reason).update();
        long id = jdbc.sql("SELECT id FROM transactions WHERE client_request_id = ?").param(reqId).query(Long.class).single();
        return queries.get(userId, id);
    }

    /** A category must be shared or the caller's own, so one user cannot attach another's private category (G-DATA-09). */
    private void requireUsableCategory(long userId, long categoryId) {
        if (jdbc.sql("SELECT COUNT(*) FROM categories WHERE id = ? AND (user_id IS NULL OR user_id = ?)").params(categoryId, userId).query(Long.class).single() == 0)
            throw new ImportException(422, "Category not found");
    }

    // ---- edits
    public TransactionDetail patch(long userId, long id, Map<String, Object> body) {
        Map<String, Object> cur = jdbc.sql("SELECT t.* FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND t.deleted_at IS NULL AND a.user_id = ?").params(id, userId).query().listOfRows()
                .stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
        boolean bank = "bank_import".equals(cur.get("source"));
        Map<String, String> allowed = bank ? BANK_EDITABLE : MANUAL_EDITABLE;
        List<String> rejected = body.keySet().stream().filter(k -> !allowed.containsKey(k)).sorted().toList();
        if (!rejected.isEmpty())
            throw new ImportException(422, "Imported rows only allow " + new TreeSet<>(allowed.keySet()) + "; cannot change " + rejected);
        if (body.isEmpty()) throw new IllegalArgumentException("nothing to change");

        return tx.execute(s -> {
            try {
                List<String> overridden = Overrides.parse((String) cur.get("user_overridden_fields"));
                for (var e : body.entrySet()) {
                    String col = allowed.get(e.getKey());
                    Object v = e.getValue();
                    if (e.getKey().equals("txnType")) TxnTypes.require(String.valueOf(v));
                    if (e.getKey().equals("amount")) { v = Money.parse(String.valueOf(v)); if (v == null || (Long) v <= 0) throw new IllegalArgumentException("amount must be greater than zero"); }
                    if (e.getKey().equals("categoryId") && v != null && String.valueOf(v).isBlank()) v = null;
                    if (e.getKey().equals("categoryId") && v != null) requireUsableCategory(userId, Long.valueOf(String.valueOf(v)));
                    if (e.getKey().equals("investmentId")) {
                        v = v == null || String.valueOf(v).isBlank() ? null : Long.valueOf(String.valueOf(v));
                        if (v != null && jdbc.sql("SELECT COUNT(*) FROM investments WHERE id = ? AND user_id = ?").params(v, userId).query(Long.class).single() == 0)
                            throw new ImportException(422, "Holding not found");
                    }
                    if (e.getKey().equals("direction") && !List.of("debit", "credit").contains(String.valueOf(v))) throw new IllegalArgumentException("direction must be debit or credit");
                    if (e.getKey().equals("txnDate")) v = LocalDate.parse(String.valueOf(v)).toString();
                    Object old = cur.get(col);
                    if (Objects.equals(old == null ? null : old.toString(), v == null ? null : v.toString())) continue;
                    jdbc.sql("UPDATE transactions SET " + col + " = ?, needs_review = 0, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?")
                            .params(v, id).update();
                    jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, ?, ?, ?)")
                            .params(id, e.getKey(), old == null ? null : old.toString(), v == null ? null : v.toString()).update();
                    if (!overridden.contains(e.getKey())) overridden.add(e.getKey());
                }
                jdbc.sql("UPDATE transactions SET user_overridden_fields = ? WHERE id = ?").params(om.writeValueAsString(overridden), id).update();
                // A retyped row may now match an auto-link pattern (FD / Zerodha). Never override an explicit holding choice.
                if (!body.containsKey("investmentId")) linker.run(userId);
                else RedemptionPairing.autoPair(jdbc, userId);
                if (body.containsKey("txnType")) {
                    // no longer a self transfer -> drop its link; marked as one -> try to pair it with the other side right away
                    if (!"self_transfer".equals(String.valueOf(body.get("txnType"))) && cur.get("transfer_group_id") != null) transfers.unlink(userId, id);
                    transfers.run(userId);
                }
            } catch (ImportException | IllegalArgumentException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }
            return queries.get(userId, id);
        });
    }

    /**
     * Link (or unlink, investmentId = null) many transactions to a holding by their IDs; optionally set their type too.
     * Same rules as a single edit: recorded in the edit history and marked as user-set so rules/linker never undo it.
     */
    public LinkResult linkInvestment(long userId, LinkInvestmentRequest b) {
        List<String> raw = b.ids();
        if (raw == null || raw.isEmpty()) throw new IllegalArgumentException("ids is required");
        Long inv = blank(b.investmentId()) == null ? null : Long.valueOf(blank(b.investmentId()));
        String type = blank(b.txnType());
        if (type != null && !type.equals("auto")) TxnTypes.require(type);
        if (inv != null && jdbc.sql("SELECT COUNT(*) FROM investments WHERE id = ? AND user_id = ?").params(inv, userId).query(Long.class).single() == 0)
            throw new ImportException(422, "Holding not found");
        String invKind = inv == null ? null : jdbc.sql("SELECT kind FROM investments WHERE id = ?").param(inv).query(String.class).single();
        List<Long> ids = raw.stream().map(x -> Long.valueOf(String.valueOf(x))).distinct().toList();
        return tx.execute(s -> {
            List<Long> updated = new ArrayList<>(), missing = new ArrayList<>(), notCounted = new ArrayList<>();
            try {
                for (long id : ids) {
                    Map<String, Object> cur = jdbc.sql("SELECT t.investment_id, t.txn_type, t.user_overridden_fields FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND t.deleted_at IS NULL AND a.user_id = ?")
                            .params(id, userId).query().listOfRows().stream().findFirst().orElse(null);
                    if (cur == null) { missing.add(id); continue; }
                    List<String> overridden = Overrides.parse((String) cur.get("user_overridden_fields"));
                    Object oldInv = cur.get("investment_id");
                    String oldType = (String) cur.get("txn_type");
                    String newType = type == null ? oldType : type.equals("auto") ? autoType(oldType, direction(id), invKind) : type;
                    if (!Objects.equals(oldInv == null ? null : oldInv.toString(), inv == null ? null : inv.toString())) {
                        jdbc.sql("UPDATE transactions SET investment_id = ? WHERE id = ?").params(inv, id).update();
                        jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, 'investmentId', ?, ?)")
                                .params(id, oldInv == null ? null : oldInv.toString(), inv == null ? null : inv.toString()).update();
                        if (!overridden.contains("investmentId")) overridden.add("investmentId");
                    }
                    if (!newType.equals(oldType)) {
                        jdbc.sql("UPDATE transactions SET txn_type = ? WHERE id = ?").params(newType, id).update();
                        jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, 'txnType', ?, ?)")
                                .params(id, oldType, newType).update();
                        if (!overridden.contains("txnType")) overridden.add("txnType");
                    }
                    jdbc.sql("UPDATE transactions SET needs_review = 0, user_overridden_fields = ?, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?")
                            .params(om.writeValueAsString(overridden), id).update();
                    updated.add(id);
                    // holdings only count investment / redemption / income / interest rows
                    if (inv != null && !List.of("investment", "investment_redemption", "income", "interest").contains(newType)) notCounted.add(id);
                }
                RedemptionPairing.autoPair(jdbc, userId);
            } catch (Exception e) {
                throw e instanceof RuntimeException re ? re : new IllegalStateException(e);
            }
            return new LinkResult(updated, missing, notCounted);
        });
    }

    private String direction(long id) {
        return jdbc.sql("SELECT direction FROM transactions WHERE id = ?").param(id).query(String.class).single();
    }

    /** txnType "auto": money out becomes investment, money back becomes redemption; rows already counted by a holding are left alone. */
    static String autoType(String current, String direction, String holdingKind) {
        if (current.equals("investment") || current.equals("investment_redemption") || current.equals("interest")) return current;
        if (current.equals("income") && !"family".equals(holdingKind)) return current;   // dividends / returns
        return direction.equals("debit") ? "investment" : "investment_redemption";
    }

    // ---- self transfers: pair the two legs by hand

    /** Rows that could be the other side of this self transfer (same amount, opposite direction, another of your accounts). */
    public List<Map<String, Object>> transferCandidates(long userId, long id) {
        return transfers.candidates(userId, id);
    }

    /** Link this row and {"peerId": n} as the two sides of one self transfer. */
    public TransactionDetail linkTransfer(long userId, long id, PeerRequest b) {
        String peer = blank(b.peerId());
        if (peer == null || !peer.replace("#", "").matches("\\d{1,12}")) throw new IllegalArgumentException("peerId is required");
        tx.executeWithoutResult(s -> transfers.link(userId, id, Long.parseLong(peer.replace("#", ""))));
        return queries.get(userId, id);
    }

    /** Unlink this row from the other side of its self transfer. Both stay self transfers. */
    public TransactionDetail unlinkTransfer(long userId, long id) {
        tx.executeWithoutResult(s -> transfers.unlink(userId, id));
        return queries.get(userId, id);
    }

    /** Re-run self-transfer pairing for the selected user (also runs after every import and every type change). */
    public MatchResult matchTransfers(long userId) {
        int before = selfTransfers(userId, true);
        tx.executeWithoutResult(s -> transfers.run(userId));
        List<TransactionView> unpaired = queries.unpairedSelfTransfers(userId);
        return new MatchResult((selfTransfers(userId, true) - before) / 2, unpaired.size(), unpaired);
    }

    private int selfTransfers(long userId, boolean linked) {
        return jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.user_id = ? AND t.deleted_at IS NULL " +
                        "AND t.txn_type = 'self_transfer' AND t.transfer_group_id IS " + (linked ? "NOT NULL" : "NULL")).param(userId).query(Integer.class).single();
    }

    // ---- flag for review (the user's own "come back to this later"; only cleared by resolving it)

    /** Flag a transaction for review, or change the note on one that is already flagged. Body: {"note": "..."} (optional). */
    public TransactionDetail flag(long userId, long id, FlagRequest b) {
        requireOwn(userId, id);
        String note = b == null ? null : blank(b.note());
        return tx.execute(s -> {
            Map<String, Object> cur = jdbc.sql("SELECT flagged_at, review_note FROM transactions WHERE id = ? AND deleted_at IS NULL").param(id)
                    .query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
            boolean was = cur.get("flagged_at") != null;
            jdbc.sql("UPDATE transactions SET flagged_at = COALESCE(flagged_at, strftime('%Y-%m-%dT%H:%M:%fZ','now')), review_note = ?, " +
                     "updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?").params(note, id).update();
            if (!was || !Objects.equals(cur.get("review_note"), note))
                jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, 'reviewFlag', ?, ?)")
                        .params(id, was ? flagText(cur.get("review_note")) : "not flagged", flagText(note)).update();
            return queries.get(userId, id);
        });
    }

    /** Resolve (un-flag) a transaction. Kept in the edit history, with the note it had. */
    public TransactionDetail resolveFlag(long userId, long id) {
        requireOwn(userId, id);
        return tx.execute(s -> {
            Map<String, Object> cur = jdbc.sql("SELECT flagged_at, review_note FROM transactions WHERE id = ? AND deleted_at IS NULL").param(id)
                    .query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
            if (cur.get("flagged_at") != null) {
                jdbc.sql("UPDATE transactions SET flagged_at = NULL, review_note = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?")
                        .param(id).update();
                jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, 'reviewFlag', ?, 'resolved')")
                        .params(id, flagText(cur.get("review_note"))).update();
            }
            return queries.get(userId, id);
        });
    }

    private static String flagText(Object note) {
        return note == null ? "flagged" : "flagged: " + note;
    }

    /** Only manual (cash) rows can be deleted, softly. */
    public Deleted delete(long userId, long id) {
        requireOwn(userId, id);
        String src = jdbc.sql("SELECT source FROM transactions WHERE id = ? AND deleted_at IS NULL").param(id).query(String.class).optional()
                .orElseThrow(() -> new ImportException(404, "Transaction not found"));
        if (!src.equals("manual")) throw new ImportException(422, "Imported rows cannot be deleted; roll back the import instead.");
        jdbc.sql("UPDATE transactions SET deleted_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?").param(id).update();
        return new Deleted(id);
    }

    /** "Apply to all from this counterparty": stores a user rule, re-applies it to rows nobody edited by hand. */
    public RuleCreated applyToCounterparty(long userId, long id) {
        requireOwn(userId, id);
        Map<String, Object> t = jdbc.sql("SELECT counterparty_name, txn_type, category_id FROM transactions WHERE id = ?").param(id).query().listOfRows()
                .stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
        if (t.get("counterparty_name") == null) throw new ImportException(422, "This row has no counterparty to build a rule from.");
        long ruleId = tx.execute(s -> rules.createCounterpartyRule((String) t.get("counterparty_name"), (String) t.get("txn_type"),
                t.get("category_id") == null ? null : ((Number) t.get("category_id")).longValue(), userId));
        return new RuleCreated(ruleId);
    }

    private static String blank(String v) { return v == null || v.isBlank() ? null : v.trim(); }
}
