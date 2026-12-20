package com.mihir.expenses.bills;

import java.time.Clock;
import com.mihir.expenses.bills.BillMatcher.Hint;
import com.mihir.expenses.bills.BillMatcher.Review;
import com.mihir.expenses.bills.BillRules.Bill;
import com.mihir.expenses.bills.BillRules.PeriodState;
import com.mihir.expenses.bills.BillViews.*;
import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

/**
 * Everything behind the Bills tab: receivers (who gets paid, and how their payments are recognised), bills (what is owed and how often),
 * and the transactions that paid them. Linking a transaction to a bill never changes the transaction.
 */
@Service
public class BillService {
    static final Set<String> FREQUENCIES = Set.of("monthly", "quarterly", "half_yearly", "yearly", "irregular");
    static final Set<String> STATUSES = Set.of("active", "paused", "closed");
    static final Set<String> HINT_KINDS = Set.of("counterparty", "vpa", "text");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final BillMatcher matcher;

    private final Clock clock;

    public BillService(JdbcClient jdbc, TransactionTemplate tx, BillMatcher matcher, Clock clock) {
        this.jdbc = jdbc; this.tx = tx; this.matcher = matcher; this.clock = clock;
    }

    private List<Review> match(long uid) { return tx.execute(s -> matcher.run(uid)); }

    // ------------------------------------------------------------------ overview

    /** Every bill with its state, the receivers, this month's totals and how many payments need a decision. */
    public BillsOverview list(long userId) {
        long uid = userId;
        // A GET must not change data. Automatic matching runs after imports and edits and on POST /bills/match (the Bills page
        // calls it when it opens); here it is only replayed to count what still needs a decision, and its changes are discarded.
        List<Review> review = tx.execute(st -> { List<Review> r = matcher.run(uid); st.setRollbackOnly(); return r; });
        LocalDate today = LocalDate.now(clock);
        LocalDate lastData = lastDataDate(uid);
        YearMonth thisMonth = YearMonth.from(today);

        long dueThisMonth = 0, paidThisMonth = 0, overduePaise = 0, upcoming30 = 0;
        int overdueCount = 0;
        List<BillListItem> out = new ArrayList<>();
        for (Map<String, Object> r : billRows(uid, null)) {
            Bill b = bill(r);
            List<BillPaymentView> pays = payments(b.id());
            Long lastAmount = pays.isEmpty() ? null : pays.get(0).amountPaise();
            BillLastPaid lastPaid = pays.isEmpty() ? null : new BillLastPaid(pays.get(0).txnDate(), pays.get(0).amountPaise());
            long paid12m = pays.stream().filter(p -> !LocalDate.parse(p.txnDate()).isBefore(today.minusMonths(12))).mapToLong(BillPaymentView::amountPaise).sum();
            List<BillPeriodView> periodViews = null;
            List<String> missed = null;
            Long gap = null;
            BillNextDue nextDue;
            String state;
            if (b.periodic()) {
                List<PeriodState> periods = BillRules.periods(b, matcher.floor(b, (String) r.get("createdAt")), paidByPeriod(b.id()), today, lastData, 24);
                periodViews = periods.stream().limit(13).map(BillService::periodView).toList();
                // next due: the earliest unpaid period whose due date is today or later; missed ones are listed apart
                PeriodState next = null;
                missed = new ArrayList<>();
                for (int i = periods.size() - 1; i >= 0; i--) {
                    PeriodState p = periods.get(i);
                    if ("paid".equals(p.state())) continue;
                    if (p.dueDate().isBefore(today)) missed.add(p.label() + ("not_imported".equals(p.state()) ? " (not imported yet)" : ""));
                    else if (next == null) next = p;
                }
                nextDue = next == null ? null : new BillNextDue(next.period(), next.label(), next.dueDate().toString(), next.paidPaise(), next.state(), null);
                state = "closed".equals(b.status()) ? "closed" : "paused".equals(b.status()) ? "paused" : worst(periods);
                if ("active".equals(b.status())) {
                    long typical = b.expectedPaise() != null ? b.expectedPaise() : lastAmount == null ? 0 : lastAmount;
                    for (PeriodState p : periods) {
                        long left = Math.max(0, typical - p.paidPaise());
                        if (YearMonth.from(p.dueDate()).equals(thisMonth)) { dueThisMonth += Math.max(typical, p.paidPaise()); paidThisMonth += p.paidPaise(); }
                        if ("overdue".equals(p.state()) || ("partial".equals(p.state()) && p.dueDate().isBefore(today))) { overdueCount++; overduePaise += left; }
                        if (!"paid".equals(p.state()) && !p.dueDate().isBefore(today) && !p.dueDate().isAfter(today.plusDays(30))) upcoming30 += left;
                    }
                }
            } else {
                List<LocalDate> dates = pays.stream().map(p -> LocalDate.parse(p.txnDate())).toList();
                gap = BillRules.medianGapDays(dates);
                nextDue = gap == null || dates.isEmpty() ? null : new BillNextDue(null, null, dates.get(0).plusDays(gap).toString(), null, null, true);
                state = "closed".equals(b.status()) ? "closed" : "paused".equals(b.status()) ? "paused" : "irregular";
                for (BillPaymentView p : pays)
                    if (YearMonth.from(LocalDate.parse(p.txnDate())).equals(thisMonth)) paidThisMonth += p.amountPaise();
            }
            out.add(new BillListItem(billRow(r), lastPaid, pays.size(), paid12m, periodViews, nextDue, missed, state, gap));
        }
        BillsSummary summary = new BillsSummary(dueThisMonth, paidThisMonth, overdueCount, overduePaise, upcoming30);
        return new BillsOverview(today.toString(), lastData == null ? null : lastData.toString(), summary, review.size(), out, receivers(uid));
    }

    private static String worst(List<PeriodState> periods) {
        for (String s : List.of("overdue", "partial", "due", "not_imported"))
            if (periods.stream().anyMatch(p -> p.state().equals(s))) return s;
        return "paid";
    }

    private static BillPeriodView periodView(PeriodState p) {
        return new BillPeriodView(p.period(), p.label(), p.dueDate().toString(), p.paidPaise(), p.state());
    }

    /** Date of the newest imported bank row: a bill that fell due after it may just not be imported yet. */
    private LocalDate lastDataDate(long uid) {
        String d = jdbc.sql("SELECT MAX(substr(t.txn_date, 1, 10)) FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                            "WHERE a.user_id = ? AND t.source = 'bank_import' AND t.deleted_at IS NULL").param(uid).query(String.class).optional().orElse(null);
        return d == null ? null : LocalDate.parse(d);
    }

    private List<Map<String, Object>> billRows(long uid, Long id) {
        return jdbc.sql("""
            SELECT b.id, b.receiver_id AS receiverId, r.name AS receiverName, b.name, b.frequency, b.due_day AS dueDay,
                   b.anchor_month AS anchorMonth, b.due_month_offset AS dueMonthOffset, b.expected_amount_paise AS expectedPaise, b.amount_tolerance_pct AS tolerancePct,
                   b.pay_from_account_id AS payFromAccountId, a.display_name AS payFromAccount, b.starts_on AS startsOn,
                   b.status, b.notes, b.created_at AS createdAt
            FROM bills b JOIN bill_receivers r ON r.id = b.receiver_id LEFT JOIN accounts a ON a.id = b.pay_from_account_id
            WHERE b.user_id = ?""" + (id == null ? "" : " AND b.id = " + id) + """

            ORDER BY CASE b.status WHEN 'active' THEN 0 WHEN 'paused' THEN 1 ELSE 2 END, r.name COLLATE NOCASE, b.name COLLATE NOCASE""")
                .param(uid).query().listOfRows();
    }

    /** The rules' view of a bill row from {@link #billRows}. */
    private static Bill bill(Map<String, Object> r) {
        return new Bill(num(r.get("id")), (String) r.get("frequency"),
                r.get("dueDay") == null ? null : ((Number) r.get("dueDay")).intValue(),
                r.get("anchorMonth") == null ? null : ((Number) r.get("anchorMonth")).intValue(),
                r.get("expectedPaise") == null ? null : num(r.get("expectedPaise")),
                r.get("tolerancePct") == null ? 10 : ((Number) r.get("tolerancePct")).intValue(),
                r.get("payFromAccountId") == null ? null : num(r.get("payFromAccountId")),
                r.get("startsOn") == null ? null : LocalDate.parse((String) r.get("startsOn")),
                (String) r.get("status"),
                r.get("dueMonthOffset") == null ? 0 : ((Number) r.get("dueMonthOffset")).intValue());
    }

    /** A bill row from {@link #billRows} as the API shows it. */
    private static BillRow billRow(Map<String, Object> r) {
        return new BillRow(num(r.get("id")), num(r.get("receiverId")), (String) r.get("receiverName"), (String) r.get("name"), (String) r.get("frequency"),
                asInt(r.get("dueDay")), asInt(r.get("anchorMonth")), asInt(r.get("dueMonthOffset")), asLong(r.get("expectedPaise")), asInt(r.get("tolerancePct")),
                asLong(r.get("payFromAccountId")), (String) r.get("payFromAccount"), (String) r.get("startsOn"), (String) r.get("status"), (String) r.get("notes"),
                (String) r.get("createdAt"));
    }

    private static Integer asInt(Object o) { return o == null ? null : ((Number) o).intValue(); }
    private static Long asLong(Object o) { return o == null ? null : ((Number) o).longValue(); }

    /** Payments of one bill, newest first, with the transaction behind each. */
    private List<BillPaymentView> payments(long billId) {
        return jdbc.sql("""
            SELECT p.txn_id AS txnId, p.period, p.amount_paise AS amountPaise, p.method,
                   substr(t.txn_date, 1, 10) AS txnDate, t.amount_paise AS txnAmountPaise, a.display_name AS account, t.channel,
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS payee, t.description, t.raw_description AS rawDescription,
                   (SELECT COUNT(*) FROM bill_payments o WHERE o.txn_id = p.txn_id AND o.bill_id <> p.bill_id) AS sharedWith
            FROM bill_payments p JOIN transactions t ON t.id = p.txn_id JOIN accounts a ON a.id = t.account_id
            WHERE p.bill_id = ? AND t.deleted_at IS NULL
            ORDER BY t.txn_date DESC, t.id DESC""").param(billId).query(BillPaymentView.class).list();
    }

    private Map<String, Long> paidByPeriod(long billId) {
        Map<String, Long> m = new HashMap<>();
        for (Map<String, Object> p : jdbc.sql("SELECT p.period, SUM(p.amount_paise) AS paid FROM bill_payments p JOIN transactions t ON t.id = p.txn_id " +
                "WHERE p.bill_id = ? AND p.period IS NOT NULL AND t.deleted_at IS NULL GROUP BY p.period").param(billId).query().listOfRows())
            m.put((String) p.get("period"), num(p.get("paid")));
        return m;
    }

    private List<BillReceiverView> receivers(long uid) {
        List<Map<String, Object>> rs = jdbc.sql("""
            SELECT r.id, r.name, r.notes, (SELECT COUNT(*) FROM bills b WHERE b.receiver_id = r.id) AS billCount
            FROM bill_receivers r WHERE r.user_id = ? ORDER BY r.name COLLATE NOCASE""").param(uid).query().listOfRows();
        Map<Long, List<BillHintView>> hints = jdbc.sql("""
            SELECT h.id, h.receiver_id AS receiverId, h.kind, h.value,
                   CASE WHEN h.kind = 'counterparty' THEN (SELECT c.display_name FROM counterparties c WHERE CAST(c.id AS TEXT) = h.value) END AS label
            FROM bill_receiver_hints h JOIN bill_receivers r ON r.id = h.receiver_id WHERE r.user_id = ? ORDER BY h.id""")
                .param(uid).query(BillHintView.class).list().stream().collect(Collectors.groupingBy(BillHintView::receiverId));
        List<BillReceiverView> out = new ArrayList<>();
        for (Map<String, Object> r : rs)
            out.add(new BillReceiverView(num(r.get("id")), (String) r.get("name"), (String) r.get("notes"), num(r.get("billCount")), hints.getOrDefault(num(r.get("id")), List.of())));
        return out;
    }

    private BillReceiverView receiver(long uid, long id) {
        return receivers(uid).stream().filter(r -> r.id() == id).findFirst().orElseThrow();
    }

    // ------------------------------------------------------------------ one bill

    /** A bill with every period since it started, its payments, and payments to its receiver that are not linked to it. */
    public BillDetail get(long userId, long id) {
        long uid = userId;
        Map<String, Object> r = ownBill(uid, id);
        match(uid);
        Bill b = bill(r);
        List<BillPeriodView> periods = BillRules.periods(b, matcher.floor(b, (String) r.get("createdAt")), paidByPeriod(id), LocalDate.now(clock), lastDataDate(uid), 60)
                .stream().map(BillService::periodView).toList();
        long receiverId = num(r.get("receiverId"));
        BillReceiverView receiver = receivers(uid).stream().filter(x -> x.id() == receiverId).findFirst().orElse(null);
        return new BillDetail(billRow(r), periods, payments(id), candidates(uid, b, receiverId), receiver);
    }

    /** Debits that match the bill's receiver but are not linked to this bill, newest first. */
    private List<BillCandidate> candidates(long uid, Bill b, long receiverId) {
        List<Hint> hints = matcher.hints(uid);
        Set<Long> linkedHere = new HashSet<>(jdbc.sql("SELECT txn_id FROM bill_payments WHERE bill_id = ?").param(b.id()).query(Long.class).list());
        List<Long> ids = new ArrayList<>();
        List<Map<String, Object>> rows = matcher.payable(uid, false);
        for (int i = rows.size() - 1; i >= 0 && ids.size() < 40; i--) {
            Map<String, Object> t = rows.get(i);
            long tid = num(t.get("id"));
            if (!linkedHere.contains(tid) && BillMatcher.receiversOf(t, hints).contains(receiverId)) ids.add(tid);
        }
        List<BillCandidate> out = new ArrayList<>();
        for (long tid : ids) {
            BillTxn t = txn(uid, tid);
            out.add(new BillCandidate(t, b.periodic() ? BillRules.key(matcher.suggestPeriod(b, LocalDate.parse(t.txnDate()), tid)) : null));
        }
        return out;
    }

    /** A transaction with where it is linked already, as the Bills tab shows it. */
    private BillTxn txn(long uid, long tid) {
        Map<String, Object> t = jdbc.sql("""
            SELECT t.id, substr(t.txn_date, 1, 10) AS txnDate, t.amount_paise AS amountPaise, a.display_name AS account, t.channel, t.txn_type AS txnType,
                   COALESCE(t.counterparty_name, t.description, t.raw_description) AS payee, t.description, t.raw_description AS rawDescription,
                   EXISTS (SELECT 1 FROM bill_ignored_txns g WHERE g.txn_id = t.id) AS ignored
            FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND a.user_id = ? AND t.deleted_at IS NULL""")
                .params(tid, uid).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "Transaction not found"));
        List<BillLink> links = jdbc.sql("""
            SELECT p.bill_id AS billId, b.name AS billName, p.period, p.amount_paise AS amountPaise, p.method
            FROM bill_payments p JOIN bills b ON b.id = p.bill_id WHERE p.txn_id = ? ORDER BY b.name""").param(tid).query(BillLink.class).list();
        return new BillTxn(num(t.get("id")), (String) t.get("txnDate"), num(t.get("amountPaise")), (String) t.get("account"), (String) t.get("channel"),
                (String) t.get("txnType"), (String) t.get("payee"), (String) t.get("description"), (String) t.get("rawDescription"), num(t.get("ignored")) != 0, links);
    }

    // ------------------------------------------------------------------ create / edit bills

    /**
     * Creates a bill. Either {@code receiverId}, or {@code receiverName} (+ optional {@code hints}: [{kind, value}]) to
     * create its receiver at the same time.
     */
    public BillDetail create(long userId, Map<String, Object> b) {
        long uid = userId;
        Long id = tx.execute(s -> {
            long receiver;
            if (b.get("receiverId") != null && !String.valueOf(b.get("receiverId")).isBlank()) {
                receiver = Long.parseLong(String.valueOf(b.get("receiverId")));
                ownReceiver(uid, receiver);
            } else {
                receiver = createReceiver(uid, str(b, "receiverName"), str(b, "receiverNotes"), hintList(b.get("hints")));
            }
            Map<String, Object> f = billFields(uid, b, null);
            jdbc.sql("INSERT INTO bills (user_id, receiver_id, name, frequency, due_day, anchor_month, due_month_offset, expected_amount_paise, amount_tolerance_pct, " +
                     "pay_from_account_id, starts_on, status, notes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(uid, receiver, f.get("name"), f.get("frequency"), f.get("due_day"), f.get("anchor_month"), f.get("due_month_offset"), f.get("expected_amount_paise"),
                            f.get("amount_tolerance_pct"), f.get("pay_from_account_id"), f.get("starts_on"), f.get("status"), f.get("notes")).update();
            return jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        });
        return get(userId, id);
    }

    public BillDetail update(long userId, long id, Map<String, Object> b) {
        long uid = userId;
        Map<String, Object> cur = ownBill(uid, id);
        tx.executeWithoutResult(s -> {
            if (b.containsKey("receiverId")) {
                long receiver = Long.parseLong(String.valueOf(b.get("receiverId")));
                ownReceiver(uid, receiver);
                jdbc.sql("UPDATE bills SET receiver_id = ? WHERE id = ?").params(receiver, id).update();
            }
            Map<String, Object> f = billFields(uid, b, cur);
            jdbc.sql("UPDATE bills SET name = ?, frequency = ?, due_day = ?, anchor_month = ?, due_month_offset = ?, expected_amount_paise = ?, amount_tolerance_pct = ?, " +
                     "pay_from_account_id = ?, starts_on = ?, status = ?, notes = ? WHERE id = ?")
                    .params(f.get("name"), f.get("frequency"), f.get("due_day"), f.get("anchor_month"), f.get("due_month_offset"), f.get("expected_amount_paise"),
                            f.get("amount_tolerance_pct"), f.get("pay_from_account_id"), f.get("starts_on"), f.get("status"), f.get("notes"), id).update();
            // hand-made links keep their period only if it is still a period of the (possibly new) schedule
            Bill nb = BillMatcher.toBill(jdbc.sql("SELECT * FROM bills WHERE id = ?").param(id).query().listOfRows().get(0));
            for (Map<String, Object> p : jdbc.sql("SELECT id, period, txn_id FROM bill_payments WHERE bill_id = ? AND method = 'manual'").param(id).query().listOfRows()) {
                String period = (String) p.get("period");
                String fixed = null;
                if (nb.periodic()) {
                    boolean ok = period != null && BillRules.parse(period).equals(BillRules.cycleStart(nb, BillRules.parse(period)));
                    if (ok) continue;
                    String d = jdbc.sql("SELECT substr(txn_date, 1, 10) FROM transactions WHERE id = ?").param(p.get("txn_id")).query(String.class).single();
                    fixed = BillRules.key(matcher.suggestPeriod(nb, LocalDate.parse(d), num(p.get("txn_id"))));
                } else if (period == null) continue;
                jdbc.sql("UPDATE bill_payments SET period = ? WHERE id = ?").params(fixed, p.get("id")).update();
            }
        });
        return get(userId, id);
    }

    /** Deletes a bill and its links (the transactions stay as they are). */
    public BillDeleted delete(long userId, long id) {
        long uid = userId;
        ownBill(uid, id);
        tx.executeWithoutResult(s -> {
            jdbc.sql("DELETE FROM bill_payments WHERE bill_id = ?").param(id).update();
            jdbc.sql("DELETE FROM bills WHERE id = ?").param(id).update();
        });
        return new BillDeleted(id);
    }

    private Map<String, Object> billFields(long uid, Map<String, Object> b, Map<String, Object> cur) {
        Map<String, Object> f = new HashMap<>();
        String name = pick(b, "name", cur, "name");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Give the bill a name");
        f.put("name", name.trim());
        String freq = pick(b, "frequency", cur, "frequency");
        if (freq == null || !FREQUENCIES.contains(freq)) throw new IllegalArgumentException("frequency must be one of " + FREQUENCIES);
        f.put("frequency", freq);
        Integer dueDay = intField(b, "dueDay", cur, "dueDay");
        Integer anchor = intField(b, "anchorMonth", cur, "anchorMonth");
        Integer offset = intField(b, "dueMonthOffset", cur, "dueMonthOffset");
        int months = BillRules.monthsPerPeriod(freq);
        if (!"irregular".equals(freq)) {
            if (dueDay == null) dueDay = 1;
            if (dueDay < 1 || dueDay > 31) throw new IllegalArgumentException("Due day must be between 1 and 31");
            if (!"monthly".equals(freq)) {
                if (anchor == null) throw new IllegalArgumentException("Pick the months the bill's periods cover");
                if (anchor < 1 || anchor > 12) throw new IllegalArgumentException("Month must be between 1 and 12");
                anchor = (anchor - 1) % months + 1;   // e.g. quarters starting in Jul are the same as quarters starting in Jan
                if (offset == null) offset = 0;
                if (offset < 0 || offset >= months) throw new IllegalArgumentException("The due month must be one of the period's " + months + " months");
            } else { anchor = null; offset = 0; }
        } else { dueDay = null; anchor = null; offset = 0; }
        f.put("due_day", dueDay);
        f.put("anchor_month", anchor);
        f.put("due_month_offset", offset);
        Long expected;
        if (b.containsKey("expectedAmount")) {
            Object v = b.get("expectedAmount");
            expected = v == null || String.valueOf(v).isBlank() ? null : Money.parse(String.valueOf(v));
            if (expected != null && expected <= 0) throw new IllegalArgumentException("Amount must be greater than zero");
        } else expected = cur == null || cur.get("expectedPaise") == null ? null : num(cur.get("expectedPaise"));
        f.put("expected_amount_paise", expected);
        Integer tol = intField(b, "tolerancePct", cur, "tolerancePct");
        if (tol == null) tol = 10;
        if (tol < 0 || tol > 100) throw new IllegalArgumentException("Tolerance must be between 0 and 100 %");
        f.put("amount_tolerance_pct", tol);
        Integer acct = intField(b, "payFromAccountId", cur, "payFromAccountId");
        if (acct != null && jdbc.sql("SELECT COUNT(*) FROM accounts WHERE id = ? AND user_id = ?").params(acct, uid).query(Long.class).single() == 0)
            throw new IllegalArgumentException("Unknown account");
        f.put("pay_from_account_id", acct);
        String starts = pick(b, "startsOn", cur, "startsOn");
        if (starts != null && !starts.isBlank()) starts = LocalDate.parse(starts.trim()).toString(); else starts = null;
        f.put("starts_on", starts);
        String status = pick(b, "status", cur, "status");
        if (status == null) status = "active";
        if (!STATUSES.contains(status)) throw new IllegalArgumentException("status must be one of " + STATUSES);
        f.put("status", status);
        String notes = pick(b, "notes", cur, "notes");
        f.put("notes", notes == null || notes.isBlank() ? null : notes.trim());
        return f;
    }

    // ------------------------------------------------------------------ receivers and their hints

    public BillReceiverView createReceiverApi(long userId, Map<String, Object> b) {
        long uid = userId;
        long id = tx.execute(s -> createReceiver(uid, str(b, "name"), str(b, "notes"), hintList(b.get("hints"))));
        match(uid);
        return receiver(uid, id);
    }

    public BillReceiverView updateReceiver(long userId, long id, Map<String, Object> b) {
        long uid = userId;
        Map<String, Object> cur = ownReceiver(uid, id);
        String name = b.containsKey("name") ? str(b, "name") : (String) cur.get("name");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Give the receiver a name");
        String notes = b.containsKey("notes") ? str(b, "notes") : (String) cur.get("notes");
        requireFreeName(uid, name.trim(), id);
        jdbc.sql("UPDATE bill_receivers SET name = ?, notes = ? WHERE id = ?").params(name.trim(), notes, id).update();
        return receiver(uid, id);
    }

    public BillDeleted deleteReceiver(long userId, long id) {
        long uid = userId;
        ownReceiver(uid, id);
        if (jdbc.sql("SELECT COUNT(*) FROM bills WHERE receiver_id = ?").param(id).query(Long.class).single() > 0)
            throw new ImportException(409, "Delete or move this receiver's bills first.");
        jdbc.sql("DELETE FROM bill_receivers WHERE id = ?").param(id).update();
        return new BillDeleted(id);
    }

    /** Adds a way to recognise the receiver's payments: {"kind": "counterparty"|"vpa"|"text", "value": "..."}. */
    public BillReceiverView addHint(long userId, long id, Map<String, Object> b) {
        long uid = userId;
        ownReceiver(uid, id);
        tx.executeWithoutResult(s -> insertHint(id, str(b, "kind"), str(b, "value")));
        match(uid);
        return receiver(uid, id);
    }

    public BillDeleted deleteHint(long userId, long id) {
        long uid = userId;
        if (jdbc.sql("SELECT COUNT(*) FROM bill_receiver_hints h JOIN bill_receivers r ON r.id = h.receiver_id WHERE h.id = ? AND r.user_id = ?")
                .params(id, uid).query(Long.class).single() == 0) throw new ImportException(404, "Hint not found");
        jdbc.sql("DELETE FROM bill_receiver_hints WHERE id = ?").param(id).update();
        match(uid);
        return new BillDeleted(id);
    }

    /** Payee names (as resolved on import) in the user's debits, for picking a receiver's counterparty hint. */
    public List<BillPayee> counterparties(long userId, String q) {
        return jdbc.sql("""
            SELECT c.id, c.display_name AS name, COUNT(*) AS payments, MAX(substr(t.txn_date, 1, 10)) AS lastDate
            FROM transactions t JOIN accounts a ON a.id = t.account_id JOIN counterparties c ON c.id = t.counterparty_id
            WHERE a.user_id = ? AND t.deleted_at IS NULL AND t.direction = 'debit' AND c.display_name LIKE ?
            GROUP BY c.id ORDER BY COUNT(*) DESC LIMIT 25""").params(userId, "%" + q.trim() + "%").query(BillPayee.class).list();
    }

    private long createReceiver(long uid, String name, String notes, List<Map<String, Object>> hints) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Give the receiver a name");
        requireFreeName(uid, name.trim(), null);
        jdbc.sql("INSERT INTO bill_receivers (user_id, name, notes) VALUES (?, ?, ?)").params(uid, name.trim(), notes).update();
        long id = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        for (Map<String, Object> h : hints) insertHint(id, str(h, "kind"), str(h, "value"));
        return id;
    }

    private void requireFreeName(long uid, String name, Long except) {
        if (jdbc.sql("SELECT COUNT(*) FROM bill_receivers WHERE user_id = ? AND name = ? COLLATE NOCASE AND id <> ?")
                .params(uid, name, except == null ? -1 : except).query(Long.class).single() > 0)
            throw new ImportException(409, "There is already a receiver called " + name);
    }

    private void insertHint(long receiverId, String kind, String value) {
        if (kind == null || !HINT_KINDS.contains(kind)) throw new IllegalArgumentException("kind must be one of " + HINT_KINDS);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Enter what to look for");
        value = value.trim();
        if (kind.equals("counterparty")) {
            if (!value.matches("\\d{1,12}") || jdbc.sql("SELECT COUNT(*) FROM counterparties WHERE id = ?").param(Long.parseLong(value)).query(Long.class).single() == 0)
                throw new IllegalArgumentException("Unknown payee");
        } else if (value.length() < 3) throw new IllegalArgumentException("Use at least 3 characters, so the hint does not match unrelated payments");
        jdbc.sql("INSERT OR IGNORE INTO bill_receiver_hints (receiver_id, kind, value) VALUES (?, ?, ?)").params(receiverId, kind, value).update();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> hintList(Object o) {
        if (o == null) return List.of();
        if (!(o instanceof List<?> l)) throw new IllegalArgumentException("hints must be a list");
        return (List<Map<String, Object>>) l;
    }

    // ------------------------------------------------------------------ links

    /**
     * Links a transaction to a bill by hand: {"period": "YYYY-MM" (default: the period it most likely pays),
     * "amount": "1200.00" (default: what is left of the transaction after its other hand-made links)}.
     * Hand-made links are never changed by automatic matching.
     */
    public BillDetail link(long userId, long id, long txnId, Map<String, Object> body) {
        long uid = userId;
        Map<String, Object> r = ownBill(uid, id);
        Bill b = bill(r);
        Map<String, Object> b2 = body == null ? Map.of() : body;
        tx.executeWithoutResult(s -> {
            Map<String, Object> t = jdbc.sql("SELECT t.amount_paise, t.direction, substr(t.txn_date, 1, 10) AS d FROM transactions t JOIN accounts a ON a.id = t.account_id " +
                    "WHERE t.id = ? AND a.user_id = ? AND t.deleted_at IS NULL").params(txnId, uid).query().listOfRows().stream().findFirst()
                    .orElseThrow(() -> new ImportException(404, "Transaction not found"));
            if (!"debit".equals(t.get("direction"))) throw new ImportException(422, "Only money going out can pay a bill.");
            long txnAmount = num(t.get("amount_paise"));
            // linking by hand takes the transaction out of automatic matching altogether
            jdbc.sql("DELETE FROM bill_payments WHERE txn_id = ? AND method = 'auto'").param(txnId).update();
            jdbc.sql("DELETE FROM bill_ignored_txns WHERE txn_id = ?").param(txnId).update();
            long elsewhere = jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM bill_payments WHERE txn_id = ? AND bill_id <> ?")
                    .params(txnId, id).query(Long.class).single();
            Long amount = str(b2, "amount") == null ? Long.valueOf(txnAmount - elsewhere) : Money.parse(str(b2, "amount"));
            if (amount == null || amount <= 0) throw new ImportException(422, "Nothing left of this payment to link: it is already split across other bills.");
            if (amount + elsewhere > txnAmount)
                throw new ImportException(422, "That is more than the payment: " + Money.format(txnAmount - elsewhere) + " of it is not linked to another bill.");
            String period = null;
            if (b.periodic()) {
                String p = str(b2, "period");
                YearMonth ym = p == null ? matcher.suggestPeriod(b, LocalDate.parse((String) t.get("d")), txnId) : YearMonth.parse(p);
                if (!ym.equals(BillRules.cycleStart(b, ym))) throw new IllegalArgumentException(p + " is not a billing period of this bill");
                period = BillRules.key(ym);
            }
            jdbc.sql("INSERT INTO bill_payments (bill_id, txn_id, period, amount_paise, method) VALUES (?, ?, ?, ?, 'manual') " +
                     "ON CONFLICT (bill_id, txn_id) DO UPDATE SET period = excluded.period, amount_paise = excluded.amount_paise, method = 'manual'")
                    .params(id, txnId, period, amount).update();
        });
        return get(userId, id);
    }

    /** Unlinks a transaction from a bill; automatic matching then leaves the transaction alone. */
    public BillDetail unlink(long userId, long id, long txnId) {
        long uid = userId;
        ownBill(uid, id);
        tx.executeWithoutResult(s -> {
            jdbc.sql("DELETE FROM bill_payments WHERE bill_id = ? AND txn_id = ?").params(id, txnId).update();
            // its automatic links to other bills go too: the whole payment is now the user's call
            jdbc.sql("DELETE FROM bill_payments WHERE txn_id = ? AND method = 'auto'").param(txnId).update();
            jdbc.sql("INSERT OR IGNORE INTO bill_ignored_txns (txn_id) VALUES (?)").param(txnId).update();
        });
        return get(userId, id);
    }

    /** Hands a transaction back to automatic matching: drops its hand-made links and its "unlinked" mark. */
    public BillTxn automatic(long userId, long txnId) {
        long uid = userId;
        txn(uid, txnId);
        tx.executeWithoutResult(s -> {
            jdbc.sql("DELETE FROM bill_payments WHERE txn_id = ? AND bill_id IN (SELECT id FROM bills WHERE user_id = ?)").params(txnId, uid).update();
            jdbc.sql("DELETE FROM bill_ignored_txns WHERE txn_id = ?").param(txnId).update();
        });
        match(uid);
        return txn(uid, txnId);
    }

    /** "Not a bill payment": drops every link of the transaction and keeps automatic matching away from it. */
    public BillTxn ignore(long userId, long txnId) {
        long uid = userId;
        txn(uid, txnId);
        tx.executeWithoutResult(s -> {
            jdbc.sql("DELETE FROM bill_payments WHERE txn_id = ? AND bill_id IN (SELECT id FROM bills WHERE user_id = ?)").params(txnId, uid).update();
            jdbc.sql("INSERT OR IGNORE INTO bill_ignored_txns (txn_id) VALUES (?)").param(txnId).update();
        });
        return txn(uid, txnId);
    }

    /** Re-runs automatic matching over all transactions. */
    public BillMatchResult matchNow(long userId) {
        return new BillMatchResult(match(userId).size());
    }

    // ------------------------------------------------------------------ review and discovery

    /** Payments to a known receiver that automatic matching could not tie to a bill, newest first. */
    public List<BillReviewItem> review(long userId) {
        long uid = userId;
        List<Review> rs = new ArrayList<>(match(uid));
        Map<Long, String> billNames = new HashMap<>(), receiverNames = new HashMap<>();
        Map<Long, Bill> bills = matcher.bills(uid);
        Map<Long, Long> billReceiver = new LinkedHashMap<>();
        jdbc.sql("SELECT id, name, receiver_id FROM bills WHERE user_id = ? ORDER BY name COLLATE NOCASE").param(uid).query().listOfRows().forEach(x -> {
            billNames.put(num(x.get("id")), (String) x.get("name"));
            billReceiver.put(num(x.get("id")), num(x.get("receiver_id")));
        });
        jdbc.sql("SELECT id, name FROM bill_receivers WHERE user_id = ?").param(uid).query().listOfRows().forEach(x -> receiverNames.put(num(x.get("id")), (String) x.get("name")));
        List<BillReviewItem> out = new ArrayList<>();
        Collections.reverse(rs);
        for (Review rv : rs) {
            BillTxn t = txn(uid, rv.txnId());
            List<BillReviewReceiver> receivers = rv.receiverIds().stream().map(id -> new BillReviewReceiver(id, receiverNames.get(id))).toList();
            List<BillReviewOption> options = new ArrayList<>();
            for (long bid : rv.billIds()) {
                Bill b = bills.get(bid);
                options.add(new BillReviewOption(bid, billNames.get(bid), b.expectedPaise(),
                        b.periodic() ? BillRules.key(matcher.suggestPeriod(b, LocalDate.parse(t.txnDate()), rv.txnId())) : null));
            }
            if (rv.reason().equals(BillRules.SEVERAL_RECEIVERS))   // any open bill of any of the receivers it could be
                for (Map.Entry<Long, Long> e : billReceiver.entrySet())
                    if (rv.receiverIds().contains(e.getValue()) && !"closed".equals(bills.get(e.getKey()).status()))
                        options.add(new BillReviewOption(e.getKey(), billNames.get(e.getKey()), null, null));
            out.add(new BillReviewItem(t, rv.reason(), receivers, options));
        }
        return out;
    }

    /**
     * Payees paid in at least three different months of the last 18 that no receiver covers yet: likely bills.
     * With a guessed frequency, due day and typical amount, ready to turn into a bill.
     */
    public List<BillDiscovery> discover(long userId) {
        long uid = userId;
        List<Hint> hints = matcher.hints(uid);
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> t : matcher.payable(uid, false)) {
            if (LocalDate.parse((String) t.get("txn_date")).isBefore(LocalDate.now(clock).minusMonths(18))) continue;
            String key = t.get("counterparty_id") != null ? "c" + num(t.get("counterparty_id"))
                    : t.get("counterparty_name") != null ? "n" + String.valueOf(t.get("counterparty_name")).trim().toUpperCase(Locale.ROOT) : null;
            if (key == null) continue;
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
            names.putIfAbsent(key, (String) t.get("counterparty_name"));
        }
        Map<Long, String> cpNames = new HashMap<>();
        jdbc.sql("SELECT id, display_name FROM counterparties").query().listOfRows().forEach(x -> cpNames.put(num(x.get("id")), (String) x.get("display_name")));
        List<BillDiscovery> out = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : groups.entrySet()) {
            List<Map<String, Object>> ts = e.getValue();
            if (ts.stream().anyMatch(t -> !BillMatcher.receiversOf(t, hints).isEmpty())) continue;   // already a receiver
            Set<String> months = ts.stream().map(t -> ((String) t.get("txn_date")).substring(0, 7)).collect(Collectors.toCollection(TreeSet::new));
            if (months.size() < 3) continue;
            List<LocalDate> dates = ts.stream().map(t -> LocalDate.parse((String) t.get("txn_date"))).toList();
            List<Long> amounts = ts.stream().map(t -> num(t.get("amount_paise"))).sorted().toList();
            Map<Integer, Long> days = dates.stream().collect(Collectors.groupingBy(LocalDate::getDayOfMonth, Collectors.counting()));
            int dueDay = days.entrySet().stream().max(Map.Entry.<Integer, Long>comparingByValue().thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                    .map(Map.Entry::getKey).orElse(1);
            long median = amounts.get(amounts.size() / 2);
            boolean steady = amounts.get(0) * 100 >= median * 90 && amounts.get(amounts.size() - 1) * 100 <= median * 110;
            String freq = BillRules.frequencyForGap(BillRules.medianGapDays(dates));
            String key = e.getKey();
            Long cp = key.startsWith("c") ? Long.valueOf(key.substring(1)) : null;
            String name = cp != null ? cpNames.getOrDefault(cp, names.get(key)) : names.get(key);
            int lastMonth = dates.get(dates.size() - 1).getMonthValue();
            int step = BillRules.monthsPerPeriod(freq);
            boolean calendar = step == 3 || step == 6;   // quarters Jan–Mar..., halves Jan–Jun / Jul–Dec
            out.add(new BillDiscovery(name, cp, ts.size(), months.size(), dates.get(dates.size() - 1).toString(), median, steady, freq, dueDay,
                    calendar ? 1 : lastMonth, calendar ? (lastMonth - 1) % step : 0));
        }
        out.sort(Comparator.comparingInt((BillDiscovery d) -> -d.months()).thenComparing(d -> String.valueOf(d.name())));
        return out.size() > 30 ? out.subList(0, 30) : out;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> ownBill(long uid, long id) {
        List<Map<String, Object>> r = billRows(uid, id);
        if (r.isEmpty()) throw new ImportException(404, "Bill not found");
        return r.get(0);
    }

    private Map<String, Object> ownReceiver(long uid, long id) {
        return jdbc.sql("SELECT * FROM bill_receivers WHERE id = ? AND user_id = ?").params(id, uid).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> new ImportException(404, "Receiver not found"));
    }

    private static String str(Map<String, Object> b, String k) {
        Object v = b.get(k);
        return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v).trim();
    }

    private static String pick(Map<String, Object> b, String k, Map<String, Object> cur, String ck) {
        if (b.containsKey(k)) return str(b, k);
        return cur == null || cur.get(ck) == null ? null : String.valueOf(cur.get(ck));
    }

    private static Integer intField(Map<String, Object> b, String k, Map<String, Object> cur, String ck) {
        String v = pick(b, k, cur, ck);
        if (v == null) return null;
        try { return Integer.valueOf(v.trim()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException(k + " must be a whole number"); }
    }

    private static long num(Object o) { return ((Number) o).longValue(); }
}
