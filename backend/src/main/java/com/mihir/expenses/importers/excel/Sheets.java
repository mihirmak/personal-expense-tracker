package com.mihir.expenses.importers.excel;

import com.mihir.expenses.importers.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;

/** Small helpers shared by the Excel parsers. Nothing here depends on fixed row numbers. */
final class Sheets {
    private Sheets() {}

    static final DateTimeFormatter DMY4 = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DMY2 = DateTimeFormatter.ofPattern("dd/MM/yy");

    /** Cell text; numeric cells become plain decimal strings (never scientific notation). */
    static String text(Cell c) {
        if (c == null) return "";
        switch (c.getCellType()) {
            case STRING: return c.getStringCellValue().trim();
            case NUMERIC:
                if (DateUtil.isCellDateFormatted(c)) return "";
                return new BigDecimal(Double.toString(c.getNumericCellValue())).stripTrailingZeros().toPlainString();
            case FORMULA:
                try { return c.getStringCellValue().trim(); } catch (Exception e) { return ""; }
            default: return "";
        }
    }

    /** Amount in paise from a text or numeric cell; null when empty. */
    static Long paise(Cell c) {
        if (c == null) return null;
        if (c.getCellType() == CellType.NUMERIC) return Money.fromDouble(c.getNumericCellValue());
        return Money.parse(text(c));
    }

    static List<String> nonBlank(Row r) {
        List<String> out = new ArrayList<>();
        if (r == null) return out;
        for (Cell c : r) { String t = text(c); if (!t.isEmpty()) out.add(t); }
        return out;
    }

    static boolean rowContains(Row r, String lower) {
        for (String s : nonBlank(r)) if (s.toLowerCase().contains(lower)) return true;
        return false;
    }

    static int colOf(Row header, String... startsWithLower) {
        for (Cell c : header) {
            String t = text(c).toLowerCase();
            for (String p : startsWithLower) if (t.startsWith(p)) return c.getColumnIndex();
        }
        return -1;
    }

    static LocalDate date(String s, boolean fourDigitYear) {
        if (s == null || s.isBlank()) return null;
        return LocalDate.parse(s.trim(), fourDigitYear ? DMY4 : DMY2);
    }

    /** First regex group found in any cell of rows [0, upTo). */
    static String find(Sheet sh, int upTo, Pattern p) {
        for (int i = 0; i < upTo && i <= sh.getLastRowNum(); i++) {
            for (String t : nonBlank(sh.getRow(i))) {
                Matcher m = p.matcher(t);
                if (m.find()) return m.group(1);
            }
        }
        return null;
    }

    /** Value for a summary label: after ':' in the same cell, else next non-blank cell to the right, else the cell below. */
    private static final Pattern NUMBER = Pattern.compile("(?i)[+-]?[\\d,]+(\\.\\d+)?\\s*(CR|DR)?");

    static String labelled(Sheet sh, int fromRow, String labelLower, String... notContaining) {
        for (int i = fromRow; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null) continue;
            for (Cell c : r) {
                String t = text(c);
                String tl = t.toLowerCase();
                if (!tl.contains(labelLower)) continue;
                boolean skip = false;
                for (String n : notContaining) if (tl.contains(n)) skip = true;
                if (skip) continue;
                int colon = t.indexOf(':');
                if (colon >= 0 && !t.substring(colon + 1).replace("-", "").trim().isEmpty())
                    return t.substring(colon + 1).trim();
                for (int k = c.getColumnIndex() + 1; k <= r.getLastCellNum(); k++) {
                    String v = text(r.getCell(k));
                    if (NUMBER.matcher(v).matches()) return v;
                }
                Row below = sh.getRow(i + 1);
                if (below != null) {
                    String v = text(below.getCell(c.getColumnIndex()));
                    if (NUMBER.matcher(v).matches()) return v;
                }
            }
        }
        return null;
    }

    static Integer intOf(String s) {
        if (s == null) return null;
        String d = s.replaceAll("[^0-9.]", "");
        return d.isEmpty() ? null : new BigDecimal(d).intValue();
    }
}
