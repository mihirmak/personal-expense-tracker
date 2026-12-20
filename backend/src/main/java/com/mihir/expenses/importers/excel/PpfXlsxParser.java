package com.mihir.expenses.importers.excel;

import static com.mihir.expenses.importers.excel.Sheets.*;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.ppf.PpfStatement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;

/**
 * SBI PPF account statement (.xlsx): a "Label : value" header (Account No, Interest Rate, Account Open Date,
 * Clear Balance, Date of Statement, Statement Form), the usual SBI table (Date · Details · Ref No./Cheque No ·
 * Debit · Credit · Balance, newest first) and a summary block whose labels sit above their values.
 */
public class PpfXlsxParser {

    private static final Pattern PRODUCT_PPF = Pattern.compile("(?i)^\\s*Product\\s*:\\s*PPF\\b");

    /** True for a PPF statement (header says Product : PPF Account). The savings parser must not take these. */
    public static boolean isPpf(Sheet sh) {
        for (int i = 0; i <= Math.min(sh.getLastRowNum(), 30); i++)
            for (String t : nonBlank(sh.getRow(i))) if (PRODUCT_PPF.matcher(t).find()) return true;
        return false;
    }

    private static int headerRow(Sheet sh) {
        for (int i = 0; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r != null && colOf(r, "date") >= 0 && colOf(r, "details") >= 0 && colOf(r, "debit") >= 0
                    && colOf(r, "credit") >= 0 && colOf(r, "balance") >= 0) return i;
        }
        return -1;
    }

    /** "Label   :   value" in any cell of rows [0, upTo); the label regex must match from the start of the cell. */
    private static String header(Sheet sh, int upTo, String labelRegex) {
        Pattern p = Pattern.compile("(?is)^\\s*" + labelRegex + "\\s*:\\s*(.*)$");
        for (int i = 0; i < upTo && i <= sh.getLastRowNum(); i++)
            for (String t : nonBlank(sh.getRow(i))) {
                Matcher m = p.matcher(t);
                if (m.find()) {
                    String v = m.group(1).trim();
                    return v.isEmpty() || v.equalsIgnoreCase("null") ? null : v;
                }
            }
        return null;
    }

    private static LocalDate dmy(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("(\\d{2})[-/](\\d{2})[-/](\\d{4})").matcher(s);
        return m.find() ? LocalDate.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))) : null;
    }

    public PpfStatement parse(Sheet sh) {
        if (!isPpf(sh)) throw new ImportException(422, "Not a PPF statement (no 'Product : PPF Account' line)");
        int h = headerRow(sh);
        if (h < 0) throw new ImportException(422, "PPF statement table header not found");
        Row hr = sh.getRow(h);
        int cDate = colOf(hr, "date"), cDet = colOf(hr, "details"), cRef = colOf(hr, "ref"),
            cDr = colOf(hr, "debit"), cCr = colOf(hr, "credit"), cBal = colOf(hr, "balance");

        String acct = header(sh, h, "Account\\s+No\\.?");
        if (acct == null || !acct.replaceAll("\\s", "").matches("\\d{6,20}"))
            throw new ImportException(422, "PPF account number not found in the statement header");
        acct = acct.replaceAll("\\s", "").replaceFirst("^0+", "");

        // ---- rows (the export lists the newest first)
        List<Object[]> raw = new ArrayList<>();
        int end = sh.getLastRowNum() + 1;
        for (int i = h + 1; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            String d = r == null ? "" : text(r.getCell(cDate));
            if (!d.matches("\\d{2}/\\d{2}/\\d{4}")) {
                if (!raw.isEmpty()) { end = i; break; }
                continue;
            }
            Long dr = paise(r.getCell(cDr)), cr = paise(r.getCell(cCr)), bal = paise(r.getCell(cBal));
            if (bal == null || (dr == null) == (cr == null))
                throw new ImportException(422, "Row " + (i + 1) + ": expected exactly one of debit/credit and a balance");
            String details = text(r.getCell(cDet)).replaceAll("\\s+", " ").trim();
            String ref = cRef >= 0 ? text(r.getCell(cRef)) : "";
            raw.add(new Object[] { date(d, true), dr != null ? "debit" : "credit", dr != null ? dr : cr, bal, details, ref.isEmpty() ? null : ref });
        }
        if (raw.size() > 1 && ((LocalDate) raw.get(0)[0]).isAfter((LocalDate) raw.get(raw.size() - 1)[0]))
            Collections.reverse(raw);   // oldest first, so the running balance can be checked

        List<ParsedRow> rows = new ArrayList<>();
        List<PpfStatement.Entry> entries = new ArrayList<>();
        for (Object[] o : raw) {
            LocalDate d = (LocalDate) o[0];
            String dir = (String) o[1], desc = (String) o[4], ref = (String) o[5];
            long amt = (Long) o[2], bal = (Long) o[3];
            rows.add(new ParsedRow(d, null, amt, dir, bal, desc, ref, "OTHER", null, null, null, null, null, false, null));
            entries.add(entry(d, dir, amt, bal, desc, ref));
        }

        // ---- header + summary
        LocalDate stmtDate = dmy(header(sh, h, "Date\\s+of\\s+Statement"));
        LocalDate openDate = dmy(header(sh, h, "Account\\s+Open\\s+Date"));
        String period = header(sh, h, "Statement\\s+(?:From|Form)");   // SBI prints "Statement Form"
        LocalDate from = null, to = null;
        if (period != null) {
            Matcher m = Pattern.compile("(\\d{2}[-/]\\d{2}[-/]\\d{4})\\s*to\\s*(\\d{2}[-/]\\d{2}[-/]\\d{4})", Pattern.CASE_INSENSITIVE).matcher(period);
            if (m.find()) { from = dmy(m.group(1)); to = dmy(m.group(2)); }
        }
        Long rateBps = null;
        String rate = header(sh, h, "Interest\\s+Rate");
        if (rate != null) {
            Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(rate);
            if (m.find()) rateBps = new BigDecimal(m.group(1)).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValue();
        }
        Long clear = Money.parse(header(sh, h, "Clear\\s+Balance"));

        Map<String, String> sum = summary(sh, end);
        ParsedStatement st = new ParsedStatement("SBI", "xlsx", acct, from, to,
                Money.parse(sum.get("brought forward")), Money.parse(sum.get("closing balance")),
                intOf(sum.get("dr count")), intOf(sum.get("cr count")),
                Money.parse(sum.get("total debits")), Money.parse(sum.get("total credits")), rows);
        return new PpfStatement(acct, stmtDate, openDate, rateBps, clear, st, entries);
    }

    private static final List<String> SUMMARY_LABELS = List.of("brought forward", "dr count", "total debits", "cr count", "total credits", "closing balance");

    /** Summary block: a row of labels with the values in the row below (falls back to "label : value" / value to the right). */
    private static Map<String, String> summary(Sheet sh, int fromRow) {
        Map<String, String> out = new HashMap<>();
        for (int i = fromRow; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null) continue;
            for (Cell c : r) {
                String label = text(c).toLowerCase().replaceAll("\\s+", " ").trim();
                if (!SUMMARY_LABELS.contains(label) || out.containsKey(label)) continue;
                Row below = sh.getRow(i + 1);
                String v = below == null ? "" : text(below.getCell(c.getColumnIndex()));
                if (v.isEmpty()) v = text(r.getCell(c.getColumnIndex() + 1));
                if (!v.isEmpty()) out.put(label, v);
            }
        }
        for (String l : SUMMARY_LABELS) if (!out.containsKey(l)) { String v = labelled(sh, fromRow, l); if (v != null) out.put(l, v); }
        return out;
    }

    private static final Pattern NEFT = Pattern.compile("(?i)\\b(NEFT|RTGS|IMPS)\\*([A-Z]{4})0[A-Z0-9]{6}\\*([A-Z0-9]+)\\*");
    private static final Pattern YONO = Pattern.compile("\\b(SBIY[A-Z0-9]{8,})");
    private static final Pattern FROM_ACCT = Pattern.compile("\\b(\\d{9,18}) OF ");

    static PpfStatement.Entry entry(LocalDate d, String dir, long amt, long bal, String desc, String ref) {
        String u = desc.toUpperCase();
        String kind = dir.equals("credit")
                ? (u.contains("INTEREST") ? "interest" : u.contains("LOAN") ? "loan_repayment" : "deposit")
                : (u.contains("LOAN") ? "loan" : "withdrawal");
        String channel = null, sref = null, sbank = null, last4 = null;
        if (!kind.equals("interest")) {
            Matcher n = NEFT.matcher(desc), y = YONO.matcher(desc), a = FROM_ACCT.matcher(desc);
            if (n.find()) { channel = n.group(1).toUpperCase(); sbank = n.group(2).toUpperCase(); sref = n.group(3); }
            else if (y.find()) { channel = "YONO"; sref = y.group(1); }
            else if (u.contains("CHQ")) { channel = "CHEQUE"; sref = ref; }
            else if (u.contains(" INB ") || u.startsWith("INB ")) channel = "INB";
            else if (u.contains("CASH")) channel = "CASH";
            else if (u.contains("TFR")) channel = "TRANSFER";
            else channel = "OTHER";
            if (sbank == null && u.contains("WITHIN SBI")) sbank = "SBI";
            if (a.find()) last4 = a.group(1).substring(a.group(1).length() - 4);
        }
        return new PpfStatement.Entry(d, kind, dir, amt, bal, desc, ref, channel, sref, sbank, last4);
    }
}
