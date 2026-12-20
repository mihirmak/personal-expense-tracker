package com.mihir.expenses.importers.pdf;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.narration.HdfcNarrationParser;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HDFC savings statement PDF (net-banking download): a ruled table
 * Date · Narration · Chq./Ref No. · Value Date · Withdrawal · Deposit · Closing Balance on every page,
 * the account header repeated on every page and a STATEMENT SUMMARY block on the last page.
 *
 * Differences from the .xls export handled here: the unused amount column holds 0.00 instead of being
 * blank, row dates may carry a 4-digit year, rows use Indian digit grouping (2,60,669.78) while the
 * summary uses Western grouping, and the summary columns are drawn without separating spaces.
 */
@Order(10)
@Component
public class HdfcPdfParser implements PdfBankParser {

    private static final int COLUMNS = 7;
    private static final Pattern DATE = Pattern.compile("\\d{2}/\\d{2}/(\\d{2}|\\d{4})");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)Account\\s*(?:number|No\\.?)\\s*:?\\s*(\\d{8,})");
    private static final Pattern ACCOUNT_LABEL = Pattern.compile("(?i)Account\\s*(?:number|No\\.?)");
    private static final Pattern PERIOD = Pattern.compile(
            "(?i)Statement\\s*From\\s*:?\\s*(\\d{2}/\\d{2}/\\d{2,4})\\s*To\\s*:?\\s*(\\d{2}/\\d{2}/\\d{2,4})");
    private static final Pattern AMOUNT = Pattern.compile("[\\d,]+\\.\\d{2}");
    private static final Pattern COUNT = Pattern.compile("\\d+");

    @Override
    public boolean supports(List<PdfPage> pages) {
        for (PdfPage p : pages)
            for (List<String> r : PdfLayout.tableRows(p, COLUMNS))
                if (isHeader(r)) return true;
        return false;
    }

    private static boolean isHeader(List<String> r) {
        return r.get(0).trim().equalsIgnoreCase("Date") && r.get(1).toLowerCase().contains("narration")
                && r.get(6).toLowerCase().contains("closing balance");
    }

    @Override
    public ParsedStatement parse(List<PdfPage> pages) {
        if (!supports(pages)) throw new ImportException(422, "HDFC table header not found in the PDF");

        List<ParsedRow> rows = new ArrayList<>();
        int pageNo = 0;
        for (PdfPage p : pages) {
            pageNo++;
            for (List<String> r : PdfLayout.tableRows(p, COLUMNS)) {
                String d = r.get(0).trim();
                if (!DATE.matcher(d).matches()) continue;   // header row (repeated on every page)
                Long wd = nonZero(r.get(4)), dp = nonZero(r.get(5));
                Long bal = Money.parse(r.get(6));
                if (bal == null || (wd == null) == (dp == null))
                    throw new ImportException(422, "Page " + pageNo + ", row dated " + d
                            + ": expected exactly one non-zero of withdrawal/deposit and a balance");
                String nar = r.get(1).replaceAll("\\s{2,}", " ").trim();
                String ref = r.get(2).trim();
                String vd = r.get(3).trim();
                ParsedRow base = new ParsedRow(date(d), DATE.matcher(vd).matches() ? date(vd) : null,
                        wd != null ? wd : dp, wd != null ? "debit" : "credit", bal, nar,
                        null, "OTHER", null, null, null, null, null, false, null);
                rows.add(base.withNarration(HdfcNarrationParser.parse(nar, ref.isEmpty() ? null : ref)));
            }
        }

        // Header (same on every page): account number and statement period.
        List<String> head = PdfLayout.textLines(pages.get(0).glyphs());
        String acct = find(head, ACCOUNT, 1);
        if (acct == null) {   // value printed slightly off the label's baseline
            String v = PdfLayout.rightOf(pages.get(0).glyphs(), ACCOUNT_LABEL);
            Matcher m = v == null ? null : Pattern.compile("^:?\\s*(\\d{8,})").matcher(v);
            if (m != null && m.find()) acct = m.group(1);
        }
        LocalDate from = null, to = null;
        String f = find(head, PERIOD, 1), t = find(head, PERIOD, 2);
        if (f != null && t != null) { from = date(f); to = date(t); }

        // Summary: the line of six values under "Opening Balance  Dr Count  Cr Count  Debits  Credits  Closing Balance".
        Long open = null, close = null, debits = null, credits = null;
        Integer drC = null, crC = null;
        List<String> tail = PdfLayout.textLines(pages.get(pages.size() - 1).glyphs());
        for (int i = 0; i < tail.size() - 1; i++) {
            String l = tail.get(i).toLowerCase();
            if (!(l.contains("opening balance") && l.contains("dr count") && l.contains("closing"))) continue;
            String[] v = tail.get(i + 1).trim().split(" ");
            if (v.length == 6 && AMOUNT.matcher(v[0]).matches() && COUNT.matcher(v[1]).matches() && COUNT.matcher(v[2]).matches()
                    && AMOUNT.matcher(v[3]).matches() && AMOUNT.matcher(v[4]).matches() && AMOUNT.matcher(v[5]).matches()) {
                open = Money.parse(v[0]);
                drC = Integer.valueOf(v[1]);
                crC = Integer.valueOf(v[2]);
                debits = Money.parse(v[3]);
                credits = Money.parse(v[4]);
                close = Money.parse(v[5]);
            }
            break;
        }
        return new ParsedStatement("HDFC", "pdf", acct, from, to, open, close, drC, crC, debits, credits, rows);
    }

    /** Amount in paise, or null for blank / 0.00 (the PDF prints 0.00 in the unused column). */
    private static Long nonZero(String s) {
        Long v = Money.parse(s);
        return v == null || v == 0 ? null : v;
    }

    private static LocalDate date(String s) {
        s = s.trim();
        return LocalDate.parse(s, DateTimeFormatter.ofPattern(s.length() == 10 ? "dd/MM/yyyy" : "dd/MM/yy"));
    }

    private static String find(List<String> lines, Pattern p, int group) {
        for (String l : lines) {
            Matcher m = p.matcher(l);
            if (m.find()) return m.group(group);
        }
        return null;
    }
}
