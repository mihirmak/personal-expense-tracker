package com.mihir.expenses.importers.excel;

import static com.mihir.expenses.importers.excel.Sheets.*;

import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;

/**
 * HDFC credit-card statement export (.xls): a block of label / value cells, an account-summary line
 * (Opening Bal - Payment/Credit + Purchases/Debits + Finance Charges = Total Dues) and the table
 * Transaction type · Customer name · Date &amp; Time · Description · (rewards) · AMT · Debit / Credit.
 * Everything is found by its text, never by a fixed row or column number: the reward column's title differs per card.
 */
public class CardXlsParser {
    static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("dd MMM, yyyy", Locale.ENGLISH);
    private static final Pattern CARD_NO = Pattern.compile("Credit\\s*Card\\s*No\\.?\\s*:?\\s*([0-9Xx*]{8,})", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROW_DATE = Pattern.compile("(\\d{2}/\\d{2}/\\d{4})\\s*/?\\s*(\\d{2}:\\d{2})?");

    /** One transaction line. Amount is always positive; direction is "debit" or "credit". */
    public static class CardRow {
        public final LocalDate date;
        public final String time;          // "HH:mm" or ""
        public final String description;
        public final long amountPaise;
        public final String direction;
        public final String cardholder;
        public CardRow(LocalDate date, String time, String description, long amountPaise, String direction, String cardholder) {
            this.date = date; this.time = time; this.description = description;
            this.amountPaise = amountPaise; this.direction = direction; this.cardholder = cardholder;
        }
    }

    public static class Statement {
        public String cardMasked;        // 411111XXXXXX1234
        public String last4;
        public LocalDate statementDate, dueDate;
        public long openingPaise, creditsPaise, purchasesPaise, financePaise, totalDuePaise;
        public Long minDuePaise, creditLimitPaise;
        public List<CardRow> rows = new ArrayList<>();

        /** Opening - credits + purchases + finance charges: the due to the paisa (the printed one is rounded to whole rupees). */
        public long calcDuePaise() { return openingPaise - creditsPaise + purchasesPaise + financePaise; }
    }

    /** A card statement has the card number line and the Debit / Credit column; a bank statement has neither. */
    public static boolean isCard(Sheet sh) {
        boolean cardNo = false, table = false;
        for (int i = 0; i <= Math.min(sh.getLastRowNum(), 60); i++) {
            Row r = sh.getRow(i);
            if (r == null) continue;
            for (String t : nonBlank(r)) {
                if (CARD_NO.matcher(t).find()) cardNo = true;
                if (t.toLowerCase().startsWith("debit / credit")) table = true;
            }
        }
        return cardNo && table;
    }

    public Statement parse(Sheet sh) {
        Statement st = new Statement();
        String card = find(sh, sh.getLastRowNum() + 1, CARD_NO);
        if (card == null) throw new ImportException(422, "Card number not found in the statement.");
        st.cardMasked = card.toUpperCase();
        st.last4 = st.cardMasked.substring(st.cardMasked.length() - 4);

        st.statementDate = longDate(valueAfter(sh, "statement date"));
        // HDFC prints "Nil" (or leaves it blank) when nothing is due: a statement with a zero balance has no due date
        st.dueDate = optionalLongDate(valueAfter(sh, "payment due date"));
        if (st.statementDate == null) throw new ImportException(422, "Statement date not found in the statement.");
        Long due = Money.parse(valueAfter(sh, "total amount due"));
        st.minDuePaise = Money.parse(valueAfter(sh, "minimum amount due"));
        st.creditLimitPaise = Money.parse(valueAfter(sh, "credit limit"));

        // account summary: a label row, the values right under it in the same columns
        int lab = -1;
        for (int i = 0; i <= sh.getLastRowNum() && lab < 0; i++) {
            Row r = sh.getRow(i);
            if (r != null && rowContains(r, "opening bal") && rowContains(r, "total dues")) lab = i;
        }
        if (lab < 0) throw new ImportException(422, "Account summary (Opening Bal … Total Dues) not found.");
        Row lr = sh.getRow(lab), vr = sh.getRow(lab + 1);
        if (vr == null) throw new ImportException(422, "Account summary values not found.");
        Long opening = paise(vr.getCell(colOf(lr, "opening bal"))), credits = paise(vr.getCell(colOf(lr, "payment")));
        Long purchases = paise(vr.getCell(colOf(lr, "purchases"))), finance = paise(vr.getCell(colOf(lr, "finance")));
        Long totalDues = paise(vr.getCell(colOf(lr, "total dues")));
        if (opening == null || credits == null || purchases == null || totalDues == null)
            throw new ImportException(422, "Account summary is incomplete.");
        st.openingPaise = opening; st.creditsPaise = credits; st.purchasesPaise = purchases;
        st.financePaise = finance == null ? 0 : finance;
        st.totalDuePaise = due != null ? due : totalDues;

        // transaction table
        int h = -1;
        for (int i = 0; i <= sh.getLastRowNum() && h < 0; i++) {
            Row r = sh.getRow(i);
            if (r != null && rowContains(r, "date & time") && rowContains(r, "debit / credit")) h = i;
        }
        if (h < 0) throw new ImportException(422, "Transaction table header not found.");
        Row hr = sh.getRow(h);
        int cDate = colOf(hr, "date & time"), cDesc = colOf(hr, "description"), cAmt = colOf(hr, "amt"),
            cDc = colOf(hr, "debit / credit"), cName = colOf(hr, "primary");
        boolean started = false;
        for (int i = h + 1; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null || nonBlank(r).isEmpty()) { if (started) break; else continue; }
            Matcher m = ROW_DATE.matcher(text(r.getCell(cDate)));
            if (!m.find()) { if (started) break; else continue; }
            started = true;
            Long amt = paise(r.getCell(cAmt));
            if (amt == null || amt <= 0) throw new ImportException(422, "Row " + (i + 1) + ": amount missing or zero.");
            String dc = text(r.getCell(cDc)).trim();
            if (!dc.isEmpty() && !dc.equalsIgnoreCase("Cr") && !dc.equalsIgnoreCase("Dr"))
                throw new ImportException(422, "Row " + (i + 1) + ": unexpected Debit / Credit marker '" + dc + "'.");
            String desc = text(r.getCell(cDesc)).replaceAll("\\s{2,}", " ").trim();
            if (desc.isEmpty()) throw new ImportException(422, "Row " + (i + 1) + ": description missing.");
            st.rows.add(new CardRow(date(m.group(1), true), m.group(2) == null ? "" : m.group(2), desc, amt,
                    dc.equalsIgnoreCase("Cr") ? "credit" : "debit", cName < 0 ? "" : text(r.getCell(cName))));
        }
        return st;
    }

    /** The first non-blank cell to the right of the cell holding exactly this label (case-insensitive). */
    private static String valueAfter(Sheet sh, String labelLower) {
        for (int i = 0; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null) continue;
            for (org.apache.poi.ss.usermodel.Cell c : r) {
                if (!text(c).toLowerCase().equals(labelLower)) continue;
                for (int k = c.getColumnIndex() + 1; k <= r.getLastCellNum(); k++) {
                    String v = text(r.getCell(k));
                    if (!v.isEmpty()) return v;
                }
            }
        }
        return null;
    }

    private static LocalDate optionalLongDate(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty() || t.equals("-") || t.equalsIgnoreCase("nil") || t.equalsIgnoreCase("n/a") || t.equalsIgnoreCase("na")) return null;
        return longDate(t);
    }

    private static LocalDate longDate(String s) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDate.parse(s.trim(), LONG_DATE); }
        catch (Exception e) { throw new ImportException(422, "Unreadable date in the statement: " + s); }
    }
}
