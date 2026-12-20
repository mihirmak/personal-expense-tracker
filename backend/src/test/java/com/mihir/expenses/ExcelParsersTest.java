package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.excel.*;
import java.util.List;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/** Synthetic workbooks laid out like the real exports (never real statements). */
class ExcelParsersTest {

    private static void put(Sheet sh, int r, Object... cells) {
        Row row = sh.createRow(r);
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] == null) continue;
            Cell c = row.createCell(i);
            if (cells[i] instanceof Double d) c.setCellValue(d); else c.setCellValue(String.valueOf(cells[i]));
        }
    }

    @Test void sbiSheet() {
        Sheet sh = new XSSFWorkbook().createSheet("sheet");
        put(sh, 0, "Account Number  :  00000000012340732");
        put(sh, 1, "Statement From  :  01-11-2026  to  30-11-2026");
        put(sh, 3, "Date", "Details", "Ref No/Cheque No", "Debit", "Credit", "Balance");
        put(sh, 4, "03/11/2026", "WDL TFR UPI/DR/632116728870/Apple Se/HDFC/billdeskpg/AP\n PL 0098765432105 AT 01234 BRANCH", "", "100.00", "", "9900.00");
        put(sh, 5, "05/11/2026", "DEP TFR UPI/CR/632649638118/ASHA KU/HDFC/ashakumari/UPI 0098765432109 AT 0123 X", "", "", "50.00", "9950.00");
        put(sh, 7, "Statement Summary");
        put(sh, 8, "Brought Forward", "10,000.00CR");
        put(sh, 9, "Dr Count", "1");
        put(sh, 10, "Cr Count", "1");
        put(sh, 11, "Total Debits", "100.00");
        put(sh, 12, "Total Credits", "50.00");
        put(sh, 13, "Closing Balance", "9,950.00CR");

        ParsedStatement st = new SbiXlsxParser().parse(sh);
        assertThat(st.rows()).hasSize(2);
        assertThat(st.rows().get(0).upiNote()).isEqualTo("APPL");
        assertThat(st.accountNumber()).isEqualTo("00000000012340732");
        assertThat(StatementValidator.allOk(StatementValidator.validate(st))).isTrue();
    }

    @Test void hdfcSheet() {
        Sheet sh = new HSSFWorkbook().createSheet("Sheet 1");
        put(sh, 0, "Account No :00000000012348491   PRIME POTENTIAL");
        put(sh, 1, "Statement From  :  01/11/2026         To  :  30/11/2026");
        put(sh, 3, "********");
        put(sh, 4, "Date", "Narration", "Chq./Ref.No.", "Value Dt", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance");
        put(sh, 5, "********");
        put(sh, 6, "01/11/26", "UPI-ABC STORE-abcstore@okaxis-UTIB0000553-123456789012-UPI", "0000123456789012", "01/11/26", 29.1, null, 970.9);
        put(sh, 7, "02/11/26", "ACH C- PREMIER ENERGIES LTD-INT-DIV", "ACH0001", "02/11/26", null, 100.0, 1070.9);
        put(sh, 8, "********");
        put(sh, 10, "STATEMENT SUMMARY  :-");
        put(sh, 11, "Opening Balance", "Dr Count", "Cr Count", "Debits", "Credits", "Closing Bal");
        put(sh, 12, 1000.0, 1.0, 1.0, 29.1, 100.0, 1070.9);

        ParsedStatement st = new HdfcXlsParser().parse(sh);
        assertThat(st.rows()).hasSize(2);
        assertThat(st.rows().get(0).amountPaise()).isEqualTo(2910L);
        assertThat(st.rows().get(0).bankRef()).isEqualTo("0000123456789012");
        assertThat(List.of(st.openingPaise(), st.closingPaise())).containsExactly(100000L, 107090L);
        assertThat(StatementValidator.allOk(StatementValidator.validate(st))).isTrue();
    }
}
