package com.mihir.expenses.importers;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money is always long paise; parsing goes through BigDecimal, never double arithmetic. */
public final class Money {
    private Money() {}

    /** Parses "3,39,272.31", "692,335.65", "145000.00", "2,15,287.31CR", "-" (-> null), "" (-> null). */
    public static Long parse(String s) {
        if (s == null) return null;
        String t = s.trim().toUpperCase().replace(",", "").replace("₹", "").replace(" ", "");
        if (t.isEmpty() || t.equals("-")) return null;
        boolean neg = false;
        if (t.endsWith("CR")) t = t.substring(0, t.length() - 2);
        else if (t.endsWith("DR")) { t = t.substring(0, t.length() - 2); neg = true; }
        if (t.isEmpty()) return null;
        try {
            return toPaise(new BigDecimal(t), neg);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a valid amount: '" + s.trim() + "'");
        }
    }

    /** Numeric spreadsheet cell: Double.toString keeps 29.1 as 29.10 instead of 29.10000000000000142. */
    public static long fromDouble(double v) {
        return toPaise(new BigDecimal(Double.toString(v)), false);
    }

    private static long toPaise(BigDecimal d, boolean neg) {
        long p;
        try {
            p = d.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {   // beyond ±92 quadrillion rupees: a typo, not money
            throw new IllegalArgumentException("Amount is too large");
        }
        return neg ? -p : p;
    }

    public static String format(long paise) {
        return BigDecimal.valueOf(paise, 2).toPlainString();
    }
}
