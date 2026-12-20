package com.mihir.expenses.bills;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * The bill arithmetic, with no database: billing periods and due dates, which period a payment pays, whether an
 * amount fits a bill, which of a receiver's bills a payment is for (including one payment split across several),
 * and the paid / due / overdue state of each period.
 *
 * <p>A period is named by its first month, "YYYY-MM". Monthly bills have one period per month; quarterly, half-yearly
 * and yearly ones start every 3 / 6 / 12 months counting from {@code anchorMonth} (1 = quarters Jan–Mar, Apr–Jun, ...),
 * and fall due on {@code dueDay} of the period's month number {@code dueOffset} (0 = its first month).
 */
public final class BillRules {
    private BillRules() {}

    /** The parts of a bill the rules need. expectedPaise null = the amount varies. */
    public record Bill(long id, String frequency, Integer dueDay, Integer anchorMonth, Long expectedPaise, int tolerancePct,
                       Long payFromAccountId, LocalDate startsOn, String status, int dueOffset) {
        /** A bill due in the first month of its period. */
        public Bill(long id, String frequency, Integer dueDay, Integer anchorMonth, Long expectedPaise, int tolerancePct,
                    Long payFromAccountId, LocalDate startsOn, String status) {
            this(id, frequency, dueDay, anchorMonth, expectedPaise, tolerancePct, payFromAccountId, startsOn, status, 0);
        }
        public boolean periodic() { return !"irregular".equals(frequency); }
    }

    /** Part of a transaction that pays one bill. */
    public record Allocation(long billId, long amountPaise) {}

    /** Which bill(s) a payment to a receiver is for; when null, {@code reason} says why it needs a person to decide. */
    public record Choice(List<Allocation> allocations, String reason) {
        static Choice of(List<Allocation> a) { return new Choice(a, null); }
        static Choice review(String reason) { return new Choice(null, reason); }
        public boolean decided() { return allocations != null; }
    }

    // review reasons, shown in the Bills tab
    public static final String SEVERAL_RECEIVERS = "several_receivers";
    public static final String AMOUNT_DIFFERS = "amount_differs";
    public static final String SEVERAL_BILLS = "several_bills";

    public static int monthsPerPeriod(String frequency) {
        return switch (frequency) {
            case "monthly" -> 1;
            case "quarterly" -> 3;
            case "half_yearly" -> 6;
            case "yearly" -> 12;
            default -> 0;
        };
    }

    /** How many days before the due date a payment already counts for that period. */
    static int earlyDays(int months) { return months == 1 ? 10 : months == 3 ? 30 : 45; }

    /** Periods before the current one a late payment may still settle. */
    static int lookback(int months) { return months == 1 ? 2 : 1; }

    public static String key(YearMonth ym) { return ym.toString(); }
    public static YearMonth parse(String period) { return YearMonth.parse(period); }

    public static LocalDate dueDate(Bill b, YearMonth p) {
        int day = b.dueDay() == null ? 1 : b.dueDay();
        YearMonth due = p.plusMonths(Math.max(0, Math.min(b.dueOffset(), monthsPerPeriod(b.frequency()) - 1)));
        return due.atDay(Math.min(day, due.lengthOfMonth()));
    }

    /** The period whose first month contains {@code d}'s month (counting cycles from the anchor month). */
    static YearMonth cycleOf(Bill b, YearMonth ym) {
        int m = monthsPerPeriod(b.frequency());
        int anchor = (b.anchorMonth() == null ? 1 : b.anchorMonth()) - 1;
        long idx = ym.getYear() * 12L + ym.getMonthValue() - 1;
        long back = Math.floorMod(idx - anchor, m);
        return ym.minusMonths(back);
    }

    /** The first month of the billing period that {@code ym} falls in. */
    public static YearMonth cycleStart(Bill b, YearMonth ym) { return b.periodic() ? cycleOf(b, ym) : ym; }

    /** The latest period that is "open" on {@code d}: its due date is at most a few days away (or already passed). */
    public static YearMonth currentPeriod(Bill b, LocalDate d) {
        int m = monthsPerPeriod(b.frequency());
        int early = earlyDays(m);
        YearMonth p = cycleOf(b, YearMonth.from(d)).plusMonths(m);   // the next period, then back
        for (int i = 0; i < 3 && dueDate(b, p).minusDays(early).isAfter(d); i++) p = p.minusMonths(m);
        return p;
    }

    /** Whether {@code paid} settles one period of the bill. */
    public static boolean settles(Bill b, long paid) {
        if (paid <= 0) return false;
        if (b.expectedPaise() == null) return true;
        return paid * 100 >= b.expectedPaise() * (100L - b.tolerancePct());
    }

    public static boolean amountFits(Bill b, long amount) {
        if (b.expectedPaise() == null) return true;
        return Math.abs(amount - b.expectedPaise()) * 100 <= b.expectedPaise() * (long) b.tolerancePct();
    }

    /**
     * The period a payment on {@code d} pays: the period open on that date (see {@link #currentPeriod}), unless that
     * one is already settled — then the nearest of the few periods before it that is not (two payments close
     * together: one was late for the earlier period). If every one of them is settled, the open period again (an
     * extra payment). Never before {@code floor}. A missing payment therefore stays visible where it is, instead of
     * pushing every later payment back a period. {@code paidSoFar} holds what each period has already received.
     */
    public static YearMonth periodFor(Bill b, LocalDate d, Map<String, Long> paidSoFar, YearMonth floor) {
        int m = monthsPerPeriod(b.frequency());
        YearMonth cur = currentPeriod(b, d);
        if (floor != null && cur.isBefore(floor)) return floor;
        if (!settles(b, paidSoFar.getOrDefault(key(cur), 0L))) return cur;
        for (int i = 1; i <= lookback(m); i++) {
            YearMonth p = cur.minusMonths((long) m * i);
            if (floor != null && p.isBefore(floor)) break;
            if (!settles(b, paidSoFar.getOrDefault(key(p), 0L))) return p;
        }
        return cur;
    }

    /** The first period a bill expects a payment for, when it has a start date. */
    public static YearMonth startPeriod(Bill b) {
        if (b.startsOn() == null) return null;
        YearMonth p = currentPeriod(b, b.startsOn());
        // a bill starting after this period's due date first falls due in the next period
        return dueDate(b, p).isBefore(b.startsOn()) ? p.plusMonths(monthsPerPeriod(b.frequency())) : p;
    }

    /**
     * Which of one receiver's bills a payment of {@code amount} from account {@code accountId} on {@code d} is for.
     * <ol>
     *   <li>bills whose amount fits (a bill whose amount varies always fits);</li>
     *   <li>if several fit: those usually paid from this account, then those with a fixed amount, else ask;</li>
     *   <li>if none fits: exactly one set of two or more fixed-amount bills whose amounts add up to the payment
     *       (it is split across them in proportion to their amounts); else, for a receiver with only one bill, a
     *       payment smaller than the bill (paid in parts); else ask.</li>
     * </ol>
     */
    public static Choice choose(List<Bill> receiverBills, long amount, long accountId, LocalDate d) {
        List<Bill> open = receiverBills.stream()
                .filter(b -> !"closed".equals(b.status()))
                .filter(b -> b.startsOn() == null || !d.isBefore(b.startsOn().minusDays(earlyDays(Math.max(1, monthsPerPeriod(b.frequency()))))))
                .toList();
        if (open.isEmpty()) return null;   // nothing to pay any more: not a bill payment
        List<Bill> fit = open.stream().filter(b -> amountFits(b, amount)).toList();
        if (fit.size() > 1) {
            List<Bill> fromAcct = fit.stream().filter(b -> b.payFromAccountId() != null && b.payFromAccountId() == accountId).toList();
            if (!fromAcct.isEmpty()) fit = fromAcct;
        }
        if (fit.size() > 1) {
            List<Bill> fixed = fit.stream().filter(b -> b.expectedPaise() != null).toList();
            if (fixed.size() == 1) fit = fixed;
        }
        if (fit.size() == 1) return Choice.of(List.of(new Allocation(fit.get(0).id(), amount)));
        if (fit.size() > 1) return Choice.review(SEVERAL_BILLS);

        List<Bill> fixed = open.stream().filter(b -> b.expectedPaise() != null).toList();
        List<List<Bill>> sets = new ArrayList<>();
        if (fixed.size() >= 2 && fixed.size() <= 12) {
            for (int mask = 1; mask < (1 << fixed.size()); mask++) {
                if (Integer.bitCount(mask) < 2) continue;
                List<Bill> s = new ArrayList<>();
                long sum = 0; int tol = 0;
                for (int i = 0; i < fixed.size(); i++)
                    if ((mask & (1 << i)) != 0) { s.add(fixed.get(i)); sum += fixed.get(i).expectedPaise(); tol = Math.max(tol, fixed.get(i).tolerancePct()); }
                if (Math.abs(amount - sum) * 100 <= sum * (long) tol) sets.add(s);
            }
        }
        if (sets.size() == 1) return Choice.of(split(sets.get(0), amount));
        if (!sets.isEmpty()) return Choice.review(SEVERAL_BILLS);
        // the receiver's only bill, paid in parts: a smaller payment counts towards it
        if (open.size() == 1 && amount < open.get(0).expectedPaise()) return Choice.of(List.of(new Allocation(open.get(0).id(), amount)));
        return Choice.review(AMOUNT_DIFFERS);
    }

    /** {@code amount} shared across bills in proportion to their expected amounts; the last bill takes the rounding. */
    static List<Allocation> split(List<Bill> bills, long amount) {
        long total = bills.stream().mapToLong(Bill::expectedPaise).sum();
        List<Allocation> out = new ArrayList<>();
        long given = 0;
        for (int i = 0; i < bills.size(); i++) {
            Bill b = bills.get(i);
            long a = i == bills.size() - 1 ? amount - given : Math.round((double) amount * b.expectedPaise() / total);
            given += a;
            out.add(new Allocation(b.id(), a));
        }
        return out;
    }

    // ------------------------------------------------------------------ status

    /** One billing period as shown in the Bills tab. */
    public record PeriodState(String period, String label, LocalDate dueDate, long paidPaise, String state) {}

    /**
     * Every period from {@code floor} up to the next one not yet open on {@code today} (newest first, at most
     * {@code max}). States: paid, partial, overdue (due date passed, not settled), due (not yet due), not_imported
     * (fell due after the newest transaction imported, so the payment may simply not be imported yet), upcoming.
     */
    public static List<PeriodState> periods(Bill b, YearMonth floor, Map<String, Long> paid, LocalDate today, LocalDate lastData, int max) {
        int m = monthsPerPeriod(b.frequency());
        if (m == 0) return List.of();
        YearMonth cur = currentPeriod(b, today);
        YearMonth next = cur.plusMonths(m);
        YearMonth from = floor == null ? cur : floor;
        List<PeriodState> out = new ArrayList<>();
        for (YearMonth p = next; !p.isBefore(from) && out.size() < max; p = p.minusMonths(m)) {
            long got = paid.getOrDefault(key(p), 0L);
            LocalDate due = dueDate(b, p);
            String state;
            if (settles(b, got)) state = "paid";
            else if (p.isAfter(cur)) state = "upcoming";
            else if (got > 0) state = "partial";
            else if (!due.isBefore(today)) state = "due";
            else if (lastData != null && lastData.isBefore(due)) state = "not_imported";
            else state = "overdue";
            out.add(new PeriodState(key(p), label(b, p), due, got, state));
        }
        return out;
    }

    public static String label(Bill b, YearMonth p) {
        int m = monthsPerPeriod(b.frequency());
        String first = p.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        if (m == 1) return first + " " + p.getYear();
        YearMonth last = p.plusMonths(m - 1);
        String end = last.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        if (m == 12) return p.getMonthValue() == 1 ? String.valueOf(p.getYear()) : first + " " + p.getYear() + " – " + end + " " + last.getYear();
        return first + "–" + end + " " + last.getYear();
    }

    /** Typical gap, in days, between payments (median), or null with fewer than two. */
    public static Long medianGapDays(List<LocalDate> dates) {
        if (dates.size() < 2) return null;
        List<LocalDate> s = new ArrayList<>(dates);
        Collections.sort(s);
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < s.size(); i++) gaps.add(ChronoUnit.DAYS.between(s.get(i - 1), s.get(i)));
        Collections.sort(gaps);
        return gaps.get(gaps.size() / 2);
    }

    /** A frequency that fits a typical gap between payments. */
    public static String frequencyForGap(Long days) {
        if (days == null) return "irregular";
        if (days >= 25 && days <= 35) return "monthly";
        if (days >= 80 && days <= 100) return "quarterly";
        if (days >= 170 && days <= 195) return "half_yearly";
        if (days >= 350 && days <= 380) return "yearly";
        return "irregular";
    }
}
