package com.mihir.expenses.bills;

import static org.junit.jupiter.api.Assertions.*;

import com.mihir.expenses.bills.BillRules.Bill;
import com.mihir.expenses.bills.BillRules.Choice;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Billing periods, due dates, which period a payment pays, and which of a receiver's bills it is for. */
class BillRulesTest {
    static Bill monthly(long id, Long expected) { return new Bill(id, "monthly", 5, null, expected, 10, null, null, "active"); }
    static YearMonth ym(String s) { return YearMonth.parse(s); }
    static LocalDate d(String s) { return LocalDate.parse(s); }

    @Test void monthlyPeriodOpensTenDaysBeforeTheDueDate() {
        Bill b = monthly(1, null);   // due on the 5th
        assertEquals(ym("2026-11"), BillRules.currentPeriod(b, d("2026-11-20")));
        assertEquals(ym("2026-12"), BillRules.currentPeriod(b, d("2026-11-25")));   // 10 days before 5 Dec
        assertEquals(ym("2026-11"), BillRules.currentPeriod(b, d("2026-11-24")));
    }

    @Test void dueDayIsClampedToShortMonths() {
        Bill b = new Bill(1, "monthly", 31, null, null, 10, null, null, "active");
        assertEquals(d("2027-02-28"), BillRules.dueDate(b, ym("2027-02")));
    }

    @Test void quarterlyHalfYearlyAndYearlyCountFromTheAnchorMonth() {
        Bill q = new Bill(1, "quarterly", 15, 2, null, 10, null, null, "active");   // Feb, May, Aug, Nov
        assertEquals(ym("2026-11"), BillRules.currentPeriod(q, d("2026-12-20")));
        assertEquals(ym("2027-02"), BillRules.currentPeriod(q, d("2027-01-20")));     // 26 days before 15 Feb
        assertEquals("Nov–Jan 2027", BillRules.label(q, ym("2026-11")));
        Bill h = new Bill(2, "half_yearly", 1, 4, null, 10, null, null, "active");  // Apr, Oct
        assertEquals(ym("2026-10"), BillRules.currentPeriod(h, d("2027-01-15")));
        Bill y = new Bill(3, "yearly", 10, 3, null, 10, null, null, "active");      // 10 March
        assertEquals(ym("2026-03"), BillRules.currentPeriod(y, d("2027-01-10")));
        assertEquals(ym("2027-03"), BillRules.currentPeriod(y, d("2027-02-01")));     // 37 days before
        assertEquals("Mar 2027 – Feb 2028", BillRules.label(y, ym("2027-03")));
    }

    @Test void calendarQuartersDueInTheirMiddleMonth() {
        Bill b = new Bill(1, "quarterly", 13, 1, null, 10, null, null, "active", 1);   // Jan–Mar, Apr–Jun, Jul–Sep, Oct–Dec; due 13 Feb/May/Aug/Nov
        assertEquals(d("2026-08-13"), BillRules.dueDate(b, ym("2026-07")));
        assertEquals(ym("2026-07"), BillRules.currentPeriod(b, d("2026-08-13")));
        assertEquals("Jul–Sep 2026", BillRules.label(b, ym("2026-07")));
        assertEquals(ym("2026-07"), BillRules.currentPeriod(b, d("2026-07-20")));   // 24 days before 13 Aug
        assertEquals(ym("2026-04"), BillRules.currentPeriod(b, d("2026-07-05")));   // more than 30 days early: still Apr–Jun's
        assertEquals(ym("2026-10"), BillRules.currentPeriod(b, d("2026-10-20")));
        assertEquals(ym("2026-07"), BillRules.cycleStart(b, ym("2026-09")));
        Bill lastMonth = new Bill(2, "quarterly", 28, 1, null, 10, null, null, "active", 2);   // due 28 Mar/Jun/Sep/Dec
        assertEquals(ym("2026-07"), BillRules.currentPeriod(lastMonth, d("2026-09-30")));
        assertEquals(ym("2026-04"), BillRules.currentPeriod(lastMonth, d("2026-08-10")));  // Jun's, paid late
    }

    @Test void aPaymentPaysThePeriodItFallsIn() {
        Bill b = monthly(1, 100000L);
        // November was never paid: a lone payment on 3 Dec is December's, and November stays visibly unpaid
        assertEquals(ym("2026-12"), BillRules.periodFor(b, d("2026-12-03"), Map.of("2026-10", 100000L), ym("2026-10")));
    }

    @Test void aSecondPaymentInOnePeriodSettlesTheUnpaidOneBefore() {
        Bill b = monthly(1, 100000L);
        Map<String, Long> paid = new HashMap<>(Map.of("2026-10", 100000L, "2026-12", 100000L));
        assertEquals(ym("2026-11"), BillRules.periodFor(b, d("2026-12-06"), paid, ym("2026-10")));
        paid.put("2026-11", 100000L);
        assertEquals(ym("2026-12"), BillRules.periodFor(b, d("2026-12-07"), paid, ym("2026-10")));   // nothing unpaid: an extra payment
    }

    @Test void neverSettlesAPeriodBeforeTheFloor() {
        Bill b = monthly(1, null);
        assertEquals(ym("2026-12"), BillRules.periodFor(b, d("2026-12-04"), Map.of(), ym("2026-12")));
    }

    @Test void partPaymentsLeaveThePeriodOpenForTheRest() {
        Bill b = monthly(1, 100000L);
        Map<String, Long> paid = new HashMap<>(Map.of("2026-11", 40000L));
        assertEquals(ym("2026-11"), BillRules.periodFor(b, d("2026-11-20"), paid, ym("2026-11")));
        assertFalse(BillRules.settles(b, 40000));
        assertTrue(BillRules.settles(b, 95000));   // within 10 %
    }

    @Test void receiversBillsAreToldApartByAmount() {
        Bill a = monthly(1, 120000L), b = monthly(2, 180000L);
        assertEquals(1, only(BillRules.choose(List.of(a, b), 121000, 9, d("2026-11-05"))));
        assertEquals(2, only(BillRules.choose(List.of(a, b), 180000, 9, d("2026-11-05"))));
    }

    @Test void onePaymentIsSplitAcrossBillsWhoseAmountsAddUp() {
        Bill a = monthly(1, 120000L), b = monthly(2, 180000L), c = monthly(3, 500000L);
        Choice ch = BillRules.choose(List.of(a, b, c), 300000, 9, d("2026-11-05"));
        assertTrue(ch.decided());
        assertEquals(List.of(new BillRules.Allocation(1, 120000), new BillRules.Allocation(2, 180000)), ch.allocations());
        // close to the sum but not exact: shared in proportion, nothing lost to rounding
        ch = BillRules.choose(List.of(a, b), 310001, 9, d("2026-11-05"));
        assertEquals(310001, ch.allocations().stream().mapToLong(BillRules.Allocation::amountPaise).sum());
    }

    @Test void unclearPaymentsAreLeftForReview() {
        Bill v1 = monthly(1, null), v2 = monthly(2, null);
        assertEquals(BillRules.SEVERAL_BILLS, BillRules.choose(List.of(v1, v2), 5000, 9, d("2026-11-05")).reason());
        assertEquals(BillRules.AMOUNT_DIFFERS, BillRules.choose(List.of(monthly(3, 100000L)), 300000, 9, d("2026-11-05")).reason());
        // smaller than one of two bills and no pair adds up: which bill is it a part of?
        assertEquals(BillRules.AMOUNT_DIFFERS, BillRules.choose(List.of(monthly(4, 120000L), monthly(5, 180000L)), 50000, 9, d("2026-11-05")).reason());
    }

    @Test void aPartPaymentOfAReceiversOnlyBillCounts() {
        assertEquals(3, only(BillRules.choose(List.of(monthly(3, 100000L)), 40000, 9, d("2026-11-05"))));
    }

    @Test void usualAccountAndFixedAmountBreakTies() {
        Bill fromHdfc = new Bill(1, "monthly", 5, null, null, 10, 2L, null, "active");
        Bill other = monthly(2, null);
        assertEquals(1, only(BillRules.choose(List.of(fromHdfc, other), 5000, 2, d("2026-11-05"))));
        Bill fixed = monthly(3, 5000L);
        assertEquals(3, only(BillRules.choose(List.of(other, fixed), 5000, 9, d("2026-11-05"))));
    }

    @Test void closedBillsAndPaymentsBeforeTheStartAreNotBillPayments() {
        Bill closed = new Bill(1, "monthly", 5, null, null, 10, null, null, "closed");
        assertNull(BillRules.choose(List.of(closed), 5000, 9, d("2026-11-05")));
        Bill later = new Bill(2, "monthly", 5, null, null, 10, null, d("2027-01-01"), "active");
        assertNull(BillRules.choose(List.of(later), 5000, 9, d("2026-11-05")));
    }

    @Test void periodStatesSeparateOverdueFromNotYetImported() {
        Bill b = monthly(1, 100000L);
        Map<String, Long> paid = Map.of("2026-09", 100000L, "2026-10", 50000L);
        List<BillRules.PeriodState> ps = BillRules.periods(b, ym("2026-09"), paid, d("2026-12-08"), d("2026-11-03"), 24);
        Map<String, String> s = new LinkedHashMap<>();
        for (BillRules.PeriodState p : ps) s.put(p.period(), p.state());
        assertEquals(Map.of("2027-01", "upcoming", "2026-12", "not_imported", "2026-11", "not_imported", "2026-10", "partial", "2026-09", "paid"), s);
        ps = BillRules.periods(b, ym("2026-09"), paid, d("2026-12-08"), d("2026-12-07"), 24);
        assertEquals("overdue", ps.stream().filter(p -> p.period().equals("2026-11")).findFirst().orElseThrow().state());
        assertEquals("overdue", ps.stream().filter(p -> p.period().equals("2026-12")).findFirst().orElseThrow().state());
    }

    @Test void frequencyGuessFromGaps() {
        assertEquals("monthly", BillRules.frequencyForGap(BillRules.medianGapDays(List.of(d("2026-01-05"), d("2026-02-04"), d("2026-03-06")))));
        assertEquals("quarterly", BillRules.frequencyForGap(91L));
        assertEquals("irregular", BillRules.frequencyForGap(null));
    }

    static long only(Choice c) {
        assertTrue(c.decided(), () -> "expected a decision, got " + c.reason());
        assertEquals(1, c.allocations().size());
        return c.allocations().get(0).billId();
    }
}
