package com.mihir.expenses.importers.excel;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import static com.mihir.expenses.importers.excel.Sheets.*;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.narration.HdfcNarrationParser;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;

/** HDFC statement export (.xls): Date · Narration · Chq./Ref.No. · Value Dt · Withdrawal · Deposit · Closing Balance. */
@Order(10)
@Component
public class HdfcXlsParser implements BankParser {

    @Override
    public boolean supports(Sheet sh) { return headerRow(sh) >= 0; }

    private int headerRow(Sheet sh) {
        for (int i = 0; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r != null && rowContains(r, "narration") && rowContains(r, "closing balance")) return i;
        }
        return -1;
    }

    @Override
    public ParsedStatement parse(Sheet sh) {
        int h = headerRow(sh);
        if (h < 0) throw new ImportException(422, "HDFC table header not found");
        Row hr = sh.getRow(h);
        int cDate = colOf(hr, "date"), cNar = colOf(hr, "narration"), cRef = colOf(hr, "chq", "ref"),
            cVal = colOf(hr, "value"), cWd = colOf(hr, "withdrawal"), cDp = colOf(hr, "deposit"),
            cBal = colOf(hr, "closing");

        List<ParsedRow> rows = new ArrayList<>();
        int end = sh.getLastRowNum() + 1;
        for (int i = h + 1; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null) continue;
            String d = text(r.getCell(cDate));
            if (d.startsWith("***")) { if (!rows.isEmpty()) { end = i; break; } else continue; }
            if (!d.matches("\\d{2}/\\d{2}/\\d{2}")) continue;
            Long wd = paise(r.getCell(cWd)), dp = paise(r.getCell(cDp));
            Long bal = paise(r.getCell(cBal));
            if (bal == null || (wd == null) == (dp == null) || (wd != null && wd == 0) || (dp != null && dp == 0))
                throw new ImportException(422, "Row " + (i + 1) + ": expected exactly one non-zero of withdrawal/deposit and a balance");
            String nar = text(r.getCell(cNar)).replaceAll("\\s{2,}", " ");
            String ref = cRef >= 0 ? text(r.getCell(cRef)) : null; // text on purpose: leading zeros matter
            String vd = cVal >= 0 ? text(r.getCell(cVal)) : "";
            ParsedRow base = new ParsedRow(date(d, false), vd.matches("\\d{2}/\\d{2}/\\d{2}") ? date(vd, false) : null,
                    wd != null ? wd : dp, wd != null ? "debit" : "credit", bal, nar,
                    null, "OTHER", null, null, null, null, null, false, null);
            rows.add(base.withNarration(HdfcNarrationParser.parse(nar, ref)));
        }

        // Metadata cells can hold several "Label :value" pairs; the number pattern stops at the first space.
        String acct = find(sh, h, Pattern.compile("Account\\s*No\\s*:?\\s*(\\d+)", Pattern.CASE_INSENSITIVE));
        LocalDate from = null, to = null;
        String per = find(sh, h, Pattern.compile("Statement\\s*From\\s*:\\s*(.+)", Pattern.CASE_INSENSITIVE));
        if (per != null) {
            Matcher m = Pattern.compile("(\\d{2}/\\d{2}/\\d{4})\\s*To\\s*:?\\s*(\\d{2}/\\d{2}/\\d{4})", Pattern.CASE_INSENSITIVE).matcher(per);
            if (m.find()) { from = date(m.group(1), true); to = date(m.group(2), true); }
        }
        Long open = Money.parse(labelled(sh, end, "opening balance"));
        Long close = Money.parse(labelled(sh, end, "closing bal", "count"));
        Integer drC = intOf(labelled(sh, end, "dr count")), crC = intOf(labelled(sh, end, "cr count"));
        Long debits = Money.parse(labelled(sh, end, "debits"));
        Long credits = Money.parse(labelled(sh, end, "credits"));
        return new ParsedStatement("HDFC", "xls", acct, from, to, open, close, drC, crC, debits, credits, rows);
    }
}
