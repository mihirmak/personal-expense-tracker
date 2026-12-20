package com.mihir.expenses.bills;

import com.mihir.expenses.bills.BillRules.Allocation;
import com.mihir.expenses.bills.BillRules.Bill;
import com.mihir.expenses.bills.BillRules.Choice;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Ties debits to bills. Idempotent: every run drops the automatic links and works them out again from all of the
 * user's transactions, so a statement imported late, out of order or overlapping another one lands in the right
 * period. Runs after every import (inside the import's database transaction) and whenever the Bills tab opens, which
 * also picks up cash entries and type changes. Links made by hand ('manual') and transactions the user unlinked
 * (bill_ignored_txns) are never changed here.
 */
@Component
public class BillMatcher {
    private final JdbcClient jdbc;
    public BillMatcher(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Transaction types that can be a bill payment. Self transfers, investments and income never are. */
    public static final String PAYABLE_TYPES = "('expense','cc_payment','fee')";

    /** A payment to a known receiver that the matcher could not tie to a bill on its own. */
    public record Review(long txnId, String reason, List<Long> receiverIds, List<Long> billIds) {}

    public record Hint(long receiverId, String kind, String value) {}

    public List<Review> run(long userId) {
        jdbc.sql("DELETE FROM bill_payments WHERE method = 'auto' AND bill_id IN (SELECT id FROM bills WHERE user_id = ?)").param(userId).update();
        // a manual link to a row that was since deleted, or became a self transfer / investment, no longer counts
        jdbc.sql("DELETE FROM bill_payments WHERE bill_id IN (SELECT id FROM bills WHERE user_id = ?) AND txn_id IN " +
                 "(SELECT id FROM transactions WHERE deleted_at IS NOT NULL)").param(userId).update();

        Map<Long, Bill> bills = bills(userId);
        Map<Long, List<Bill>> byReceiver = new HashMap<>();
        for (Map<String, Object> r : jdbc.sql("SELECT id, receiver_id FROM bills WHERE user_id = ?").param(userId).query().listOfRows())
            byReceiver.computeIfAbsent(num(r.get("receiver_id")), k -> new ArrayList<>()).add(bills.get(num(r.get("id"))));
        List<Hint> hints = hints(userId);
        List<Review> review = new ArrayList<>();
        if (hints.isEmpty()) return review;

        // what manual links already paid, per bill and period
        Map<Long, Map<String, Long>> paid = new HashMap<>();
        Map<Long, YearMonth> manualFloor = new HashMap<>();
        for (Map<String, Object> p : jdbc.sql("""
                SELECT p.bill_id, p.period, p.amount_paise FROM bill_payments p JOIN bills b ON b.id = p.bill_id
                WHERE b.user_id = ? AND p.method = 'manual' AND p.period IS NOT NULL""").param(userId).query().listOfRows()) {
            long bill = num(p.get("bill_id"));
            String period = (String) p.get("period");
            paid.computeIfAbsent(bill, k -> new HashMap<>()).merge(period, num(p.get("amount_paise")), Long::sum);
            YearMonth ym = BillRules.parse(period);
            manualFloor.merge(bill, ym, (a, b) -> a.isBefore(b) ? a : b);
        }

        // decide which bill(s) each payment is for
        Map<Long, List<long[]>> pending = new LinkedHashMap<>();   // bill -> [txnId, amount, epochDay]
        for (Map<String, Object> t : payable(userId, true, true)) {
            Set<Long> receivers = receiversOf(t, hints);
            if (receivers.isEmpty()) continue;
            long txnId = num(t.get("id"));
            long paise = num(t.get("amount_paise"));
            // an investment (e.g. an insurance premium tagged to a holding) counts only when a fixed bill amount fits it
            if ("investment".equals(t.get("txn_type"))) {
                receivers.removeIf(r -> byReceiver.getOrDefault(r, List.of()).stream().noneMatch(b -> fixedFit(b, paise)));
                if (receivers.isEmpty()) continue;
            }
            // two receivers share a hint: the amount settles it when only one of them has a bill that fits
            if (receivers.size() > 1) {
                List<Long> fitting = receivers.stream().filter(r -> byReceiver.getOrDefault(r, List.of()).stream()
                        .anyMatch(b -> !"closed".equals(b.status()) && BillRules.amountFits(b, paise))).toList();
                if (fitting.size() == 1) receivers = new TreeSet<>(fitting);
            }
            if (receivers.size() > 1) { review.add(new Review(txnId, BillRules.SEVERAL_RECEIVERS, List.copyOf(receivers), List.of())); continue; }
            long receiver = receivers.iterator().next();
            List<Bill> rb = byReceiver.getOrDefault(receiver, List.of());
            LocalDate d = date(t.get("txn_date"));
            Choice c = BillRules.choose(rb, num(t.get("amount_paise")), num(t.get("account_id")), d);
            if (c == null) continue;
            if (!c.decided()) {
                review.add(new Review(txnId, c.reason(), List.of(receiver), rb.stream().filter(b -> !"closed".equals(b.status())).map(Bill::id).toList()));
                continue;
            }
            for (Allocation a : c.allocations()) pending.computeIfAbsent(a.billId(), k -> new ArrayList<>()).add(new long[]{txnId, a.amountPaise(), d.toEpochDay()});
        }

        // then which period each one pays, oldest first
        for (Map.Entry<Long, List<long[]>> e : pending.entrySet()) {
            Bill b = bills.get(e.getKey());
            List<long[]> rows = e.getValue();
            rows.sort(Comparator.<long[]>comparingLong(r -> r[2]).thenComparingLong(r -> r[0]));
            Map<String, Long> got = paid.computeIfAbsent(b.id(), k -> new HashMap<>());
            YearMonth floor = null;
            if (b.periodic()) {
                floor = BillRules.startPeriod(b);
                if (floor == null) {
                    YearMonth first = BillRules.currentPeriod(b, LocalDate.ofEpochDay(rows.get(0)[2]));
                    YearMonth man = manualFloor.get(b.id());
                    floor = man != null && man.isBefore(first) ? man : first;
                }
            }
            List<String> periods = new ArrayList<>();
            for (long[] r : rows) {
                String period = null;
                if (b.periodic()) {
                    period = BillRules.key(BillRules.periodFor(b, LocalDate.ofEpochDay(r[2]), got, floor));
                    got.merge(period, r[1], Long::sum);
                }
                periods.add(period);
            }
            // a late payment moved back a period: give the earlier payment the earlier period, so periods follow dates
            if (b.periodic()) Collections.sort(periods);
            for (int i = 0; i < rows.size(); i++)
                jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, ?, ?, 'auto') " +
                         "ON CONFLICT (bill_id, txn_id) DO NOTHING").params(b.id(), rows.get(i)[0], periods.get(i), rows.get(i)[1]).update();
        }
        return review;
    }

    /**
     * The user's debits that could be a bill payment, oldest first. With {@code free} only those not linked by hand
     * and not unlinked by the user (what automatic matching may use).
     */
    public List<Map<String, Object>> payable(long userId, boolean free) {
        return payable(userId, free, false);
    }

    private List<Map<String, Object>> payable(long userId, boolean free, boolean investments) {
        String types = investments ? "('expense','cc_payment','fee','investment')" : PAYABLE_TYPES;
        return jdbc.sql("""
            SELECT t.id, t.account_id, substr(t.txn_date, 1, 10) AS txn_date, t.amount_paise, t.counterparty_id, t.counterparty_vpa,
                   t.counterparty_name, t.raw_description, t.description, t.txn_type
            FROM transactions t JOIN accounts a ON a.id = t.account_id
            WHERE a.user_id = ? AND t.deleted_at IS NULL AND t.direction = 'debit' AND t.transfer_group_id IS NULL
              AND t.txn_type IN """ + types + (free ? """
              AND NOT EXISTS (SELECT 1 FROM bill_ignored_txns g WHERE g.txn_id = t.id)
              AND NOT EXISTS (SELECT 1 FROM bill_payments p WHERE p.txn_id = t.id AND p.method = 'manual')""" : "") + """

            ORDER BY t.txn_date, t.id""").param(userId).query().listOfRows();
    }

    public List<Hint> hints(long userId) {
        return jdbc.sql("SELECT h.receiver_id, h.kind, h.value FROM bill_receiver_hints h JOIN bill_receivers r ON r.id = h.receiver_id WHERE r.user_id = ?")
                .param(userId).query().listOfRows().stream()
                .map(r -> new Hint(num(r.get("receiver_id")), (String) r.get("kind"), (String) r.get("value"))).toList();
    }

    /** Receivers whose hints match a transaction row (columns as in {@link #payable}). */
    public static Set<Long> receiversOf(Map<String, Object> t, List<Hint> hints) {
        Set<Long> out = new TreeSet<>();
        for (Hint h : hints) if (matches(h, t)) out.add(h.receiverId());
        return out;
    }

    /** An open bill with a fixed amount that {@code paise} is within tolerance of. */
    public static boolean fixedFit(Bill b, long paise) {
        return !"closed".equals(b.status()) && b.expectedPaise() != null && BillRules.amountFits(b, paise);
    }

    public static boolean matches(Hint h, Map<String, Object> t) {
        String v = h.value().trim();
        if (v.isEmpty()) return false;
        return switch (h.kind()) {
            case "counterparty" -> t.get("counterparty_id") != null && String.valueOf(num(t.get("counterparty_id"))).equals(v);
            case "vpa" -> contains(t.get("counterparty_vpa"), v);
            case "text" -> contains(t.get("raw_description"), v) || contains(t.get("counterparty_name"), v) || contains(t.get("description"), v);
            default -> false;
        };
    }

    private static boolean contains(Object hay, String needle) {
        return hay != null && String.valueOf(hay).toUpperCase(Locale.ROOT).contains(needle.toUpperCase(Locale.ROOT));
    }

    public Map<Long, Bill> bills(long userId) {
        Map<Long, Bill> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.sql("SELECT * FROM bills WHERE user_id = ? ORDER BY id").param(userId).query().listOfRows())
            out.put(num(r.get("id")), toBill(r));
        return out;
    }

    public static Bill toBill(Map<String, Object> r) {
        return new Bill(num(r.get("id")), (String) r.get("frequency"), intOrNull(r.get("due_day")), intOrNull(r.get("anchor_month")),
                r.get("expected_amount_paise") == null ? null : num(r.get("expected_amount_paise")),
                r.get("amount_tolerance_pct") == null ? 10 : (int) num(r.get("amount_tolerance_pct")),
                r.get("pay_from_account_id") == null ? null : num(r.get("pay_from_account_id")),
                r.get("starts_on") == null || String.valueOf(r.get("starts_on")).isBlank() ? null : date(r.get("starts_on")),
                (String) r.get("status"),
                r.get("due_month_offset") == null ? 0 : (int) num(r.get("due_month_offset")));
    }

    /**
     * The first period a bill is tracked from: its start date, else its oldest linked payment, else the period open
     * when the bill was created.
     */
    public YearMonth floor(Bill b, String createdAt) {
        if (!b.periodic()) return null;
        YearMonth s = BillRules.startPeriod(b);
        if (s != null) return s;
        String min = jdbc.sql("SELECT MIN(period) FROM bill_payments WHERE bill_id = ? AND period IS NOT NULL").param(b.id())
                .query(String.class).optional().orElse(null);
        if (min != null) return BillRules.parse(min);
        return BillRules.currentPeriod(b, date(createdAt));
    }

    /** The period a hand-made link of a payment on {@code d} defaults to, given what the bill has already received. */
    public YearMonth suggestPeriod(Bill b, LocalDate d, long excludeTxnId) {
        Map<String, Long> got = new HashMap<>();
        for (Map<String, Object> p : jdbc.sql("SELECT period, amount_paise FROM bill_payments WHERE bill_id = ? AND period IS NOT NULL AND txn_id <> ?")
                .params(b.id(), excludeTxnId).query().listOfRows())
            got.merge((String) p.get("period"), num(p.get("amount_paise")), Long::sum);
        YearMonth floor = BillRules.startPeriod(b);
        if (floor == null && !got.isEmpty()) floor = got.keySet().stream().map(BillRules::parse).min(Comparator.naturalOrder()).orElse(null);
        if (floor == null) floor = BillRules.currentPeriod(b, d);
        return BillRules.periodFor(b, d, got, floor);
    }

    static long num(Object o) { return ((Number) o).longValue(); }
    static Integer intOrNull(Object o) { return o == null ? null : ((Number) o).intValue(); }
    static LocalDate date(Object o) { return LocalDate.parse(String.valueOf(o).substring(0, 10)); }
}
