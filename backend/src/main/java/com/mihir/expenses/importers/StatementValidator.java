package com.mihir.expenses.importers;

import java.util.ArrayList;
import java.util.List;

/** Validation checks; any failed check blocks the commit. */
public final class StatementValidator {
    private StatementValidator() {}

    public record Check(String name, boolean ok, String detail) {}

    public static List<Check> validate(ParsedStatement s) {
        List<Check> out = new ArrayList<>();
        List<ParsedRow> rows = s.rows();

        String bad = null;
        if (s.openingPaise() != null) {
            long prev = s.openingPaise();
            for (int i = 0; i < rows.size() && bad == null; i++) {
                ParsedRow r = rows.get(i);
                long exp = r.direction().equals("debit") ? prev - r.amountPaise() : prev + r.amountPaise();
                if (exp != r.balanceAfterPaise())
                    bad = "row " + (i + 1) + ": expected " + Money.format(exp) + " but statement says " + Money.format(r.balanceAfterPaise());
                prev = r.balanceAfterPaise();
            }
        } else bad = "opening balance not found in statement";
        out.add(new Check("Running balance continuity", bad == null, bad == null ? rows.size() + " rows chain from the opening balance" : bad));

        int dr = (int) rows.stream().filter(r -> r.direction().equals("debit")).count(), cr = rows.size() - dr;
        long sd = rows.stream().filter(r -> r.direction().equals("debit")).mapToLong(ParsedRow::amountPaise).sum();
        long sc = rows.stream().filter(r -> r.direction().equals("credit")).mapToLong(ParsedRow::amountPaise).sum();

        out.add(cmp("Row count", s.drCount() == null || s.crCount() == null ? null : (long) s.drCount() + s.crCount(), rows.size(), false));
        out.add(cmp("Debit count", s.drCount() == null ? null : s.drCount().longValue(), dr, false));
        out.add(cmp("Credit count", s.crCount() == null ? null : s.crCount().longValue(), cr, false));
        out.add(cmp("Total debits", s.debitsPaise(), sd, true));
        out.add(cmp("Total credits", s.creditsPaise(), sc, true));
        Long last = rows.isEmpty() ? s.openingPaise() : rows.get(rows.size() - 1).balanceAfterPaise();
        out.add(cmp("Closing balance", s.closingPaise(), last == null ? 0 : last, true));
        return out;
    }

    private static Check cmp(String name, Long stated, long actual, boolean money) {
        if (stated == null) return new Check(name, false, "not found in statement summary");
        String a = money ? Money.format(actual) : String.valueOf(actual), t = money ? Money.format(stated) : String.valueOf(stated);
        return new Check(name, stated == actual, "statement " + t + " / parsed " + a);
    }

    public static boolean allOk(List<Check> checks) { return checks.stream().allMatch(Check::ok); }
}
