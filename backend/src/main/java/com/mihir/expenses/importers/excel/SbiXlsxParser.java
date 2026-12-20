package com.mihir.expenses.importers.excel;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import static com.mihir.expenses.importers.excel.Sheets.*;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.narration.SbiNarrationParser;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;

/** SBI statement export: Date · Details · Ref No/Cheque No · Debit · Credit · Balance. */
@Order(20)
@Component
public class SbiXlsxParser implements BankParser {

    @Override
    public boolean supports(Sheet sh) { return headerRow(sh) >= 0 && !PpfXlsxParser.isPpf(sh); }   // PPF statements share this table layout

    private int headerRow(Sheet sh) {
        for (int i = 0; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r != null && rowContains(r, "details") && rowContains(r, "debit") && rowContains(r, "credit")
                    && colOf(r, "date") >= 0 && colOf(r, "balance") >= 0) return i;
        }
        return -1;
    }

    @Override
    public ParsedStatement parse(Sheet sh) {
        int h = headerRow(sh);
        if (h < 0) throw new ImportException(422, "SBI table header not found");
        Row hr = sh.getRow(h);
        int cDate = colOf(hr, "date"), cDet = colOf(hr, "details"), cRef = colOf(hr, "ref"),
            cDr = colOf(hr, "debit"), cCr = colOf(hr, "credit"), cBal = colOf(hr, "balance");

        List<ParsedRow> rows = new ArrayList<>();
        int end = sh.getLastRowNum() + 1;
        for (int i = h + 1; i <= sh.getLastRowNum(); i++) {
            Row r = sh.getRow(i);
            if (r == null) { if (!rows.isEmpty()) { end = i; break; } else continue; }
            String d = text(r.getCell(cDate));
            if (!d.matches("\\d{2}/\\d{2}/\\d{4}")) {
                if (!rows.isEmpty()) { end = i; break; }
                continue;
            }
            Long dr = paise(r.getCell(cDr)), cr = paise(r.getCell(cCr));
            Long bal = paise(r.getCell(cBal));
            if (bal == null || (dr == null) == (cr == null))
                throw new ImportException(422, "Row " + (i + 1) + ": expected exactly one of debit/credit and a balance");
            String details = text(r.getCell(cDet));
            String norm = SbiNarrationParser.normalize(details);
            // WDL/DEP prefix as a cross-check of the direction
            String dir = dr != null ? "debit" : "credit";
            if (norm.startsWith("WDL") && dir.equals("credit") || norm.startsWith("DEP") && dir.equals("debit"))
                throw new ImportException(422, "Row " + (i + 1) + ": WDL/DEP prefix disagrees with the Debit/Credit column");
            String refCol = cRef >= 0 ? text(r.getCell(cRef)) : null;
            ParsedRow base = new ParsedRow(date(d, true), null, dr != null ? dr : cr, dir, bal, norm,
                    null, "OTHER", null, null, null, null, null, false, null);
            rows.add(base.withNarration(SbiNarrationParser.parse(norm, refCol)));
        }

        String acct = find(sh, h, Pattern.compile("Account\\s*Number\\s*:\\s*(\\d+)", Pattern.CASE_INSENSITIVE));
        LocalDate from = null, to = null;
        String per = find(sh, h, Pattern.compile("Statement\\s*From\\s*:\\s*(.+)", Pattern.CASE_INSENSITIVE));
        if (per != null) {
            Matcher m = Pattern.compile("(\\d{2}[-/]\\d{2}[-/]\\d{4})\\s*to\\s*(\\d{2}[-/]\\d{2}[-/]\\d{4})", Pattern.CASE_INSENSITIVE).matcher(per);
            if (m.find()) { from = date(m.group(1).replace('-', '/'), true); to = date(m.group(2).replace('-', '/'), true); }
        }
        Long open = Money.parse(labelled(sh, end, "brought forward"));
        Long close = Money.parse(labelled(sh, end, "closing balance"));
        Integer drC = intOf(labelled(sh, end, "dr count")), crC = intOf(labelled(sh, end, "cr count"));
        Long debits = Money.parse(labelled(sh, end, "total debits"));
        Long credits = Money.parse(labelled(sh, end, "total credits"));
        return new ParsedStatement("SBI", "xlsx", acct, from, to, open, close, drC, crC, debits, credits, rows);
    }
}
