package com.mihir.expenses.classify;

import com.mihir.expenses.bills.BillMatcher;
import com.mihir.expenses.bills.BillRules;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What an import preview suggests for a row. First answer wins:
 * <ol>
 *   <li>the user's own rules;</li>
 *   <li>a bill: the row matches a bill's receiver (and its amount, when the bill has a fixed one), so it is
 *       classified like that bill's earlier payments;</li>
 *   <li>the user's earlier hand edits of the same payee (name + UPI id + direction), when the last few agree;</li>
 *   <li>the other rules, then the defaults.</li>
 * </ol>
 * Only rows edited by hand are learned from, so a wrong suggestion never reinforces itself.
 */
@Component
public class ImportClassifier {
    /** How many of the latest hand-edited rows of a payee must agree. */
    static final int LOOKBACK = 3;
    private static final Pattern LONG_NUMBER = Pattern.compile("\\d{4,}");

    private final JdbcClient jdbc;
    private final RuleEngine rules;
    private final BillMatcher bills;
    private final CounterpartyService counterparties;

    public ImportClassifier(JdbcClient jdbc, RuleEngine rules, BillMatcher bills, CounterpartyService counterparties) {
        this.jdbc = jdbc; this.rules = rules; this.bills = bills; this.counterparties = counterparties;
    }

    /** {@code source} is null when the rules decided; otherwise it says, for the preview, where the suggestion came from. */
    public record Suggestion(RuleEngine.Result result, String source) {
        public static Suggestion rule(RuleEngine.Result r) { return new Suggestion(r, null); }
    }

    /** One-off classification; an import should use {@link #session} so rules, bills and edit history are read once. */
    public Suggestion classify(RuleEngine.Facts f, String bank, String vpa, long userId) {
        return session(userId).classify(f, bank, vpa);
    }

    /** Classifies many rows for one user, reading that user's rules, bills and hand-edit history once (G-PERF-02). */
    public Session session(long userId) { return new Session(userId); }

    public final class Session {
        private final long userId;
        private final RuleEngine.RuleSet ruleSet;
        private List<BillMatcher.Hint> hints;
        private Map<Long, BillRules.Bill> allBills;
        private List<long[]> billReceivers;                                  // {bill id, receiver id}
        private final Map<Long, Optional<Precedent>> lastPayment = new HashMap<>();
        private final Map<Long, String> billNames = new HashMap<>();
        private final Map<String, Map<String, List<Edited>>> history = new HashMap<>();   // direction -> payee key -> newest first
        private final Map<Long, Boolean> activeHolding = new HashMap<>();

        private Session(long userId) { this.userId = userId; this.ruleSet = rules.load(userId); }

        /** {@code bank} is the counterparty-alias namespace: the bank, or bank + "_CARD" for card rows. */
        public Suggestion classify(RuleEngine.Facts f, String bank, String vpa) {
            Optional<RuleEngine.Result> own = rules.ownRule(f, ruleSet);
            if (own.isPresent()) return Suggestion.rule(own.get());
            RuleEngine.Result byRule = rules.classify(f, ruleSet);
            Suggestion s = fromBill(f, bank, vpa, byRule);
            if (s == null) s = fromHistory(f, vpa, byRule);
            return s != null ? s : Suggestion.rule(byRule);
        }

        private Suggestion fromBill(RuleEngine.Facts f, String bank, String vpa, RuleEngine.Result byRule) {
            if (!"debit".equals(f.direction())) return null;
            if (hints == null) hints = bills.hints(userId);
            if (hints.isEmpty()) return null;
            Map<String, Object> row = new HashMap<>();
            row.put("counterparty_id", counterparties.find(bank, f.counterparty(), vpa));
            row.put("counterparty_vpa", vpa);
            row.put("counterparty_name", f.counterparty());
            row.put("raw_description", f.raw());
            Set<Long> receivers = BillMatcher.receiversOf(row, hints);
            if (receivers.isEmpty()) return null;

            if (allBills == null) {
                allBills = bills.bills(userId);
                billReceivers = new ArrayList<>();
                for (Map<String, Object> b : jdbc.sql("SELECT id, receiver_id FROM bills WHERE user_id = ?").param(userId).query().listOfRows())
                    billReceivers.add(new long[] {((Number) b.get("id")).longValue(), ((Number) b.get("receiver_id")).longValue()});
            }
            List<BillRules.Bill> candidates = new ArrayList<>();
            for (long[] b : billReceivers)
                if (receivers.contains(b[1])) {
                    BillRules.Bill bill = allBills.get(b[0]);
                    if (!"closed".equals(bill.status())) candidates.add(bill);
                }
            List<BillRules.Bill> fit = candidates.stream().filter(b -> BillMatcher.fixedFit(b, f.amountPaise())).toList();
            // no fixed amount fits: only a single bill whose amount varies is still a safe answer
            if (fit.isEmpty() && candidates.size() == 1 && candidates.get(0).expectedPaise() == null) fit = candidates;
            if (fit.size() != 1) return null;

            long billId = fit.get(0).id();
            Precedent last = lastPayment.computeIfAbsent(billId, id -> jdbc.sql("SELECT t.txn_type, t.category_id, t.investment_id FROM bill_payments p " +
                    "JOIN transactions t ON t.id = p.txn_id WHERE p.bill_id = ? AND t.deleted_at IS NULL " +
                    "ORDER BY (t.category_id IS NULL), (" + Overrides.has("t", "categoryId") + " " +
                    "OR " + Overrides.has("t", "txnType") + ") DESC, t.txn_date DESC, t.id DESC LIMIT 1")
                    .param(id).query().listOfRows().stream().findFirst().map(Precedent::of)).orElse(null);
            if (last == null) return null;
            String name = billNames.computeIfAbsent(billId, id -> jdbc.sql("SELECT name FROM bills WHERE id = ?").param(id).query(String.class).single());
            return new Suggestion(apply(last, byRule), "bill: " + name);
        }

        /** A hand-edited debit/credit of this user, with the fixed-amount bills it paid (a bill row says nothing about other amounts). */
        private record Edited(Precedent precedent, List<long[]> fixedBills) {
            /** True when it paid a fixed-amount bill whose amount (± tolerance) this row's amount does not fit. */
            boolean paidOtherAmount(long amountPaise) {
                for (long[] b : fixedBills)   // {expected, tolerance pct}
                    if (Math.abs(amountPaise - b[0]) * 100 > b[0] * b[1]) return true;
                return false;
            }
        }

        private Map<String, List<Edited>> editedBy(String direction) {
            return history.computeIfAbsent(direction, d -> {
                Map<String, List<Edited>> byKey = new HashMap<>();
                for (Map<String, Object> t : jdbc.sql("SELECT t.counterparty_name, t.counterparty_vpa, t.raw_description, t.txn_type, " +
                        "t.category_id, t.investment_id, " +
                        "(SELECT group_concat(b.expected_amount_paise || ':' || b.amount_tolerance_pct, ',') FROM bill_payments p JOIN bills b ON b.id = p.bill_id " +
                        " WHERE p.txn_id = t.id AND b.expected_amount_paise IS NOT NULL) AS fixed_bills " +
                        "FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                        "WHERE a.user_id = ? AND t.direction = ? AND t.source = 'bank_import' AND t.deleted_at IS NULL " +
                        "AND (" + Overrides.has("t", "txnType") + " OR " + Overrides.has("t", "categoryId") + " " +
                        "OR " + Overrides.has("t", "investmentId") + ") " +
                        "ORDER BY t.txn_date DESC, t.id DESC")
                        .params(userId, d).query().listOfRows()) {
                    String key = payeeKey((String) t.get("counterparty_name"), (String) t.get("counterparty_vpa"), (String) t.get("raw_description"));
                    if (key == null) continue;
                    List<long[]> fixed = new ArrayList<>();
                    if (t.get("fixed_bills") != null)
                        for (String pair : ((String) t.get("fixed_bills")).split(",")) {
                            String[] x = pair.split(":");
                            fixed.add(new long[] {Long.parseLong(x[0]), Long.parseLong(x[1])});
                        }
                    byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(new Edited(Precedent.of(t), fixed));
                }
                return byKey;
            });
        }

        private Suggestion fromHistory(RuleEngine.Facts f, String vpa, RuleEngine.Result byRule) {
            String key = payeeKey(f.counterparty(), vpa, f.raw());
            if (key == null) return null;
            List<Precedent> latest = new ArrayList<>();
            for (Edited e : editedBy(f.direction()).getOrDefault(key, List.of())) {
                if (e.paidOtherAmount(f.amountPaise())) continue;
                latest.add(e.precedent());
                if (latest.size() == LOOKBACK) break;
            }
            if (latest.isEmpty() || new HashSet<>(latest).size() > 1) return null;   // mixed uses: don't guess
            return new Suggestion(apply(latest.get(0), byRule), "your earlier edits");
        }

        private RuleEngine.Result apply(Precedent p, RuleEngine.Result byRule) {
            Long holding = p.investmentId();
            if (holding != null && !activeHolding.computeIfAbsent(holding, h ->
                    jdbc.sql("SELECT COUNT(*) FROM investments WHERE id = ? AND user_id = ? AND status = 'active'")
                            .params(h, userId).query(Long.class).single() > 0)) holding = null;
            return new RuleEngine.Result(p.txnType(), p.categoryId() != null ? p.categoryId() : byRule.categoryId(), false, holding);
        }
    }

    /**
     * Who a row is with: the payee name and UPI id (one gateway name can serve very different payees), or, when the bank
     * gives no name, the narration with long numbers (refs, card and account numbers) blanked out.
     */
    static String payeeKey(String name, String vpa, String raw) {
        String who = name != null && !name.isBlank() ? name.trim()
                : raw == null || raw.isBlank() ? null : "RAW:" + LONG_NUMBER.matcher(raw.trim().replaceAll("\\s+", " ")).replaceAll("#");
        if (who == null) return null;
        return (who + "|" + (vpa == null ? "" : vpa.trim())).toUpperCase(Locale.ROOT);
    }

    private record Precedent(String txnType, Long categoryId, Long investmentId) {
        static Precedent of(Map<String, Object> t) {
            Object c = t.get("category_id"), i = t.get("investment_id");
            return new Precedent((String) t.get("txn_type"), c == null ? null : ((Number) c).longValue(), i == null ? null : ((Number) i).longValue());
        }
    }

}
