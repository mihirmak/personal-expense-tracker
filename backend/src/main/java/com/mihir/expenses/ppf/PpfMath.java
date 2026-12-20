package com.mihir.expenses.ppf;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * PPF interest rules, computed from the account's own ledger (no rate table needed):
 * interest for a month is earned on the lowest balance between the close of the 5th and the end of the month,
 * and the year's interest is credited on 31 March, rounded to the rupee. A financial year runs 1 April – 31 March.
 */
public final class PpfMath {
    private PpfMath() {}

    public static final long YEARLY_LIMIT_PAISE = 150_000_00L;

    /** One ledger row as the maths needs it (oldest first). */
    public record Row(LocalDate date, String kind, String direction, long amountPaise, long balanceAfterPaise) {}

    public record FyRow(String fy, LocalDate start, LocalDate end, boolean complete,
                        long openingPaise, long depositsPaise, long withdrawalsPaise, long interestPaise, long closingPaise,
                        long limitLeftPaise,
                        long interestBasePaise,        // sum of the 12 monthly minimum balances
                        Long impliedRateBps,           // rate the credited interest works out to (complete years)
                        Long expectedInterestPaise,    // at the statement's rate (complete years)
                        long lostToLateDepositsPaise) {}

    public record LateDeposit(LocalDate date, long amountPaise, long rateBps, long lostPaise) {}

    public record CurrentYear(String fy, int monthsElapsed, long accruedPaise, long projectedPaise, long depositsPaise, long limitLeftPaise) {}

    public record Summary(LocalDate openDate, LocalDate maturityDate, long balancePaise, long depositedPaise, long withdrawnPaise,
                          long interestPaise, Double xirrPercent, List<FyRow> years, List<LateDeposit> lateDeposits,
                          long lostToLateDepositsPaise, CurrentYear currentYear) {}

    /** Matures after 15 full financial years counted from the end of the year the account was opened in. */
    public static LocalDate maturity(LocalDate openDate) {
        if (openDate == null) return null;
        return fyStart(openDate).plusYears(16);   // 1 April, 15 years after the end of the opening year
    }

    public static LocalDate fyStart(LocalDate d) {
        int y = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return LocalDate.of(y, 4, 1);
    }

    public static String fyLabel(LocalDate start) {
        return start.getYear() + "-" + String.format("%02d", (start.getYear() + 1) % 100);
    }

    /** Balance at the end of {@code d} (0 before the first row). */
    static long balanceOn(List<Row> rows, LocalDate d) {
        long b = 0;
        for (Row r : rows) { if (r.date().isAfter(d)) break; b = r.balanceAfterPaise(); }
        return b;
    }

    /** Lowest balance between the close of the 5th and the end of the month. */
    static long monthlyMin(List<Row> rows, YearMonth m) {
        long min = balanceOn(rows, m.atDay(5));
        for (Row r : rows)
            if (r.date().getDayOfMonth() > 5 && YearMonth.from(r.date()).equals(m)) min = Math.min(min, r.balanceAfterPaise());
        return min;
    }

    /** base * rateBps / 10000 / 12, in paise, rounded to the rupee like the bank does. */
    static long interestRupees(long basePaise, long rateBps) {
        return BigDecimal.valueOf(basePaise).multiply(BigDecimal.valueOf(rateBps))
                .divide(BigDecimal.valueOf(10000L * 12L * 100L), 0, RoundingMode.HALF_UP).longValueExact() * 100;
    }

    /** One month's interest on {@code paise}, unrounded (paise). */
    static long oneMonth(long paise, long rateBps) {
        return BigDecimal.valueOf(paise).multiply(BigDecimal.valueOf(rateBps))
                .divide(BigDecimal.valueOf(10000L * 12L), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * @param rows    the ledger, oldest first
     * @param openDate account open date (from the statement header; falls back to the first row)
     * @param rateBps current rate printed on the statement, used for the current year and to check past years
     * @param asOf    the statement date (how far the ledger is known)
     */
    public static Summary summarize(List<Row> rows, LocalDate openDate, Long rateBps, LocalDate asOf) {
        if (openDate == null && !rows.isEmpty()) openDate = rows.get(0).date();
        if (asOf == null) asOf = rows.isEmpty() ? (openDate != null ? openDate : LocalDate.EPOCH) : rows.get(rows.size() - 1).date();   // pure: no clock here
        long rate = rateBps == null ? 0 : rateBps;
        List<FyRow> years = new ArrayList<>();
        List<LateDeposit> late = new ArrayList<>();
        CurrentYear current = null;
        long dep = 0, wd = 0, intr = 0, lostTotal = 0;
        for (Row r : rows) {
            if (r.kind().equals("deposit")) dep += r.amountPaise();
            else if (r.kind().equals("interest")) intr += r.amountPaise();
            else if (r.kind().equals("withdrawal")) wd += r.amountPaise();
        }
        if (openDate != null) {
            for (LocalDate s = fyStart(openDate); !s.isAfter(asOf); s = s.plusYears(1)) {
                LocalDate e = s.plusYears(1).minusDays(1);
                boolean complete = !asOf.isBefore(e);
                long open = balanceOn(rows, s.minusDays(1)), close = balanceOn(rows, complete ? e : asOf);
                long d = 0, w = 0, in = 0;
                for (Row r : rows) {
                    if (r.date().isBefore(s) || r.date().isAfter(e)) continue;
                    switch (r.kind()) {
                        case "deposit" -> d += r.amountPaise();
                        case "withdrawal" -> w += r.amountPaise();
                        case "interest" -> in += r.amountPaise();
                        default -> {}
                    }
                }
                long base = 0;
                int elapsed = 0;
                for (int k = 0; k < 12; k++) {
                    YearMonth m = YearMonth.from(s).plusMonths(k);
                    if (!complete && !m.atEndOfMonth().isBefore(asOf)) break;
                    base += monthlyMin(rows, m);
                    elapsed++;
                }
                Long implied = null, expected = null;
                if (complete && base > 0) {
                    implied = BigDecimal.valueOf(in).multiply(BigDecimal.valueOf(12L * 10000L))
                            .divide(BigDecimal.valueOf(base), 0, RoundingMode.HALF_UP).longValueExact();
                    if (rate > 0) expected = interestRupees(base, rate);
                }
                long yearRate = implied != null && in > 0 ? roundToFiveBps(implied) : rate;
                long lost = 0;
                for (Row r : rows)
                    if (r.kind().equals("deposit") && !r.date().isBefore(s) && !r.date().isAfter(e) && r.date().getDayOfMonth() > 5 && yearRate > 0) {
                        long l = oneMonth(r.amountPaise(), yearRate);
                        late.add(new LateDeposit(r.date(), r.amountPaise(), yearRate, l));
                        lost += l;
                    }
                lostTotal += lost;
                years.add(new FyRow(fyLabel(s), s, e, complete, open, d, w, in, close, Math.max(0, YEARLY_LIMIT_PAISE - d),
                        base, implied, expected, lost));
                if (!complete) {
                    long accrued = rate > 0 ? interestRupees(base, rate) : 0;
                    long projBase = base + (12L - elapsed) * balanceOn(rows, asOf);
                    current = new CurrentYear(fyLabel(s), elapsed, accrued, rate > 0 ? interestRupees(projBase, rate) : 0, d,
                            Math.max(0, YEARLY_LIMIT_PAISE - d));
                }
            }
        }
        long balance = rows.isEmpty() ? 0 : rows.get(rows.size() - 1).balanceAfterPaise();
        // the return counts this year's interest earned so far, though the bank only credits it on 31 March
        long accrued = current == null ? 0 : current.accruedPaise();
        return new Summary(openDate, maturity(openDate), balance, dep, wd, intr, xirr(rows, balance + accrued, asOf), years, late, lostTotal, current);
    }

    /** Implied rates come out like 709.97 bps from rupee rounding; the declared rates are multiples of 0.05%. */
    static long roundToFiveBps(long bps) { return Math.round(bps / 5.0) * 5; }

    /** Annualised return (XIRR, %) of deposits/withdrawals against today's balance; null if it cannot be solved. */
    static Double xirr(List<Row> rows, long balance, LocalDate asOf) {
        List<long[]> flows = new ArrayList<>();   // {days from asOf (<= 0), amount}
        for (Row r : rows) {
            long days = ChronoUnit.DAYS.between(asOf, r.date());
            if (r.kind().equals("deposit")) flows.add(new long[] { days, -r.amountPaise() });
            else if (r.kind().equals("withdrawal")) flows.add(new long[] { days, r.amountPaise() });
        }
        if (flows.isEmpty() || balance <= 0) return null;
        flows.add(new long[] { 0, balance });
        double lo = -0.99, hi = 1.0;
        if (npv(flows, lo) * npv(flows, hi) > 0) return null;
        for (int i = 0; i < 200; i++) {
            double mid = (lo + hi) / 2;
            if (npv(flows, lo) * npv(flows, mid) <= 0) hi = mid; else lo = mid;
        }
        return Math.round((lo + hi) / 2 * 10000) / 100.0;
    }

    private static double npv(List<long[]> flows, double r) {
        double s = 0;
        for (long[] f : flows) s += f[1] / Math.pow(1 + r, f[0] / 365.0);
        return s;
    }
}
