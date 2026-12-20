package com.mihir.expenses.importers.pdf;

import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.importers.pdf.PdfPage.Glyph;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scapia (Federal Bank) credit-card statement PDF. Page 1 carries the dates, limit and account summary
 * (Previous balance - Payments and refunds + Transactions + Cash withdrawal + Fees and interest = New balance);
 * the following pages list one transaction per line: "25-10-2026 · 18:31  Merchant  ₹150.00  [coins]"
 * (2025 statements write the date as "22 Jul 2025"), with credits printed as "+₹...". The table has no ruled cells, and words are separated only by a gap
 * (no space characters), so lines are rebuilt from glyph positions. Labels are compared without spaces.
 *
 * Returns the same statement model as the HDFC card export, so preview, checks and commit are shared.
 */
public class ScapiaCardPdfParser {

    private static final Pattern ROW_START = Pattern.compile(
            "^(\\d{2}-\\d{2}-\\d{4}|\\d{2} ?[A-Za-z]{3} ?\\d{4}) ?· ?(\\d{2}:\\d{2})\\s*(.*)$");
    private static final Pattern ROW_AMOUNT = Pattern.compile("^(\\+)? ?₹ ?([\\d,]+\\.\\d{2})$");
    private static final Pattern MONEY = Pattern.compile("([+-])?₹([\\d,]+\\.\\d{2})");
    private static final Pattern HEADER_DATE = Pattern.compile("\\d{2}[A-Za-z]{3}\\d{4}");
    private static final Pattern CARD_NO = Pattern.compile("X{8,}(\\d{4})");
    private static final DateTimeFormatter ROW_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");   // newer statements
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("ddMMMyyyy", Locale.ENGLISH);

    /** A gap this wide (relative to the font size) separates two words; kerning gaps are far smaller. */
    private static final float WORD_GAP = 0.15f;
    /** A gap this wide separates two columns of a transaction line. */
    private static final float COLUMN_GAP = 1.5f;

    public boolean supports(List<PdfPage> pages) {
        if (pages.isEmpty()) return false;
        boolean scapia = false, summary = false;
        for (List<Glyph> line : PdfLayout.lines(pages.get(0).glyphs())) {
            String s = squash(line).toLowerCase();
            if (s.contains("scapia")) scapia = true;
            if (s.contains("previousbalance")) summary = true;
        }
        return scapia && summary;
    }

    public CardXlsParser.Statement parse(List<PdfPage> pages) {
        if (!supports(pages)) throw new ImportException(422, "Scapia statement summary not found in the PDF.");
        CardXlsParser.Statement st = new CardXlsParser.Statement();
        List<Glyph> first = pages.get(0).glyphs();
        List<List<Glyph>> lines = PdfLayout.lines(first);

        for (List<Glyph> line : lines) {
            Matcher m = CARD_NO.matcher(squash(line));
            if (m.find()) { st.cardMasked = m.group(); st.last4 = m.group(1); break; }   // first of the Visa / RuPay pair
        }
        if (st.last4 == null) throw new ImportException(422, "Card number not found in the statement.");

        List<String> dates = below(lines, "statementdate", HEADER_DATE, 2);
        st.statementDate = LocalDate.parse(dates.get(0), SHORT_DATE);
        st.dueDate = LocalDate.parse(dates.get(1), SHORT_DATE);
        st.minDuePaise = signed(below(lines, "minimumdue", MONEY, 2).get(1));
        st.creditLimitPaise = signed(below(lines, "totallimit", MONEY, 2).get(1));

        st.openingPaise = summaryValue(first, lines, "previousbalance");
        st.creditsPaise = Math.abs(summaryValue(first, lines, "paymentsandrefunds"));
        st.purchasesPaise = Math.abs(summaryValue(first, lines, "transactions")) + Math.abs(summaryValue(first, lines, "cashwithdrawal"));
        st.financePaise = Math.abs(summaryValue(first, lines, "feesandinterest"));
        st.totalDuePaise = summaryValue(first, lines, "newbalance");

        int pageNo = 0;
        for (PdfPage p : pages) {
            pageNo++;
            for (List<Glyph> line : PdfLayout.lines(p.glyphs())) {
                List<String> cols = columns(line);
                if (cols.isEmpty()) continue;
                Matcher row = ROW_START.matcher(cols.get(0));
                if (!row.matches()) continue;
                String desc = row.group(3).trim();
                int at = 1;
                // the 2025 layout leaves a wide gap after the time, which makes the merchant a column of its own
                if (desc.isEmpty() && cols.size() > 2) { desc = cols.get(1); at = 2; }
                Matcher amount = null;
                for (; at < cols.size(); at++) {   // anything between merchant and amount is a badge ("Payment")
                    Matcher m = ROW_AMOUNT.matcher(cols.get(at));
                    if (m.matches()) { amount = m; break; }
                }
                if (amount == null || desc.isEmpty())
                    throw new ImportException(422, "Page " + pageNo + ": could not read the transaction dated " + row.group(1) + " " + row.group(2) + ".");
                st.rows.add(new CardXlsParser.CardRow(rowDate(row.group(1)), row.group(2), desc,
                        Money.parse(amount.group(2)), amount.group(1) == null ? "debit" : "credit", ""));
            }
        }
        return st;
    }

    /** "25-10-2026", or "22 Jul 2025" as printed by the 2025 statements. */
    private static LocalDate rowDate(String s) {
        return s.indexOf('-') > 0 ? LocalDate.parse(s, ROW_DATE) : LocalDate.parse(s.replace(" ", ""), SHORT_DATE);
    }

    /** The columns of one line: text runs separated by a wide gap, with single spaces between words. */
    private static List<String> columns(List<Glyph> line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        Glyph prev = null;
        for (Glyph g : line) {
            if (g.isSpace()) continue;
            if (prev != null) {
                float gap = g.x0() - prev.x1();
                if (gap > g.size() * COLUMN_GAP) { out.add(sb.toString()); sb.setLength(0); }
                else if (gap > g.size() * WORD_GAP) sb.append(' ');
            }
            sb.append(g.text());
            prev = g;
        }
        if (!sb.isEmpty()) out.add(sb.toString());
        return out;
    }

    private static String squash(List<Glyph> line) {
        StringBuilder sb = new StringBuilder();
        for (Glyph g : line) if (!g.isSpace()) sb.append(g.text());
        return sb.toString();
    }

    /** The first {@code count} matches on the lines below the label (header values sit under their labels). */
    private static List<String> below(List<List<Glyph>> lines, String label, Pattern value, int count) {
        for (int i = 0; i < lines.size(); i++) {
            if (!squash(lines.get(i)).toLowerCase().contains(label)) continue;
            for (int k = i + 1; k < Math.min(lines.size(), i + 8); k++) {
                List<String> found = value.matcher(squash(lines.get(k))).results().map(r -> r.group()).toList();
                if (found.size() >= count) return found;
            }
        }
        throw new ImportException(422, "Scapia statement: value for '" + label + "' not found.");
    }

    /** The amount to the right of an account-summary label, on (nearly) the same baseline. */
    private static long summaryValue(List<Glyph> glyphs, List<List<Glyph>> lines, String label) {
        for (List<Glyph> line : lines) {
            List<Glyph> ink = line.stream().filter(g -> !g.isSpace()).toList();
            StringBuilder text = new StringBuilder();
            List<Glyph> at = new ArrayList<>();
            for (Glyph g : ink) for (int k = 0; k < g.text().length(); k++) { text.append(g.text().charAt(k)); at.add(g); }
            // lower-cased per character so the positions stay aligned with the glyphs
            int pos = text.toString().toLowerCase(Locale.ROOT).indexOf(label);
            if (pos < 0) continue;
            Glyph end = at.get(pos + label.length() - 1);
            List<Glyph> right = new ArrayList<>(glyphs.stream()
                    .filter(g -> !g.isSpace() && g.x0() > end.x1() && Math.abs(g.baseline() - end.baseline()) <= 4)
                    .toList());
            right.sort((a, b) -> Float.compare(a.x0(), b.x0()));
            Matcher m = MONEY.matcher(squash(right));
            if (m.find()) return signed(m.group());
        }
        throw new ImportException(422, "Scapia statement: '" + label + "' not found in the account summary.");
    }

    private static long signed(String money) {
        Matcher m = MONEY.matcher(money);
        if (!m.matches()) throw new ImportException(422, "Unreadable amount in the statement: " + money);
        long v = Money.parse(m.group(2));
        return "-".equals(m.group(1)) ? -v : v;
    }
}
