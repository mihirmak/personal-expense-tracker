package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.StatementValidator;
import com.mihir.expenses.importers.excel.PpfXlsxParser;
import com.mihir.expenses.importers.excel.SbiXlsxParser;
import com.mihir.expenses.ppf.PpfMath;
import com.mihir.expenses.ppf.PpfStatement;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/** Synthetic workbook laid out like SBI's PPF statement export (never a real statement). */
class PpfParserTest {

    private static void put(Sheet sh, int r, Object... cells) {
        Row row = sh.createRow(r);
        for (int i = 0; i < cells.length; i++) if (cells[i] != null) row.createCell(i).setCellValue(String.valueOf(cells[i]));
    }

    static Sheet sheet() {
        Sheet sh = new XSSFWorkbook().createSheet("Statement");
        put(sh, 0, "Mr. TEST PERSON", "State Bank of India");
        put(sh, 3, "Date of Statement               :       10-06-2022", "Branch Code                  :         01234");
        put(sh, 4, "Clear Balance                     :       3,71,617.00CR");
        put(sh, 6, "Lien                                     :       0.00", "Account No                     :        11112222333");
        put(sh, 7, "Interest Rate                       :       7.10 % p.a.", "Product                           :        PPF Account");
        put(sh, 8, "Account Open Date            :       06/02/2021");
        put(sh, 9, "Account maturity Date        :       null");
        put(sh, 11, "Statement Form     :     06-02-2021 to 10-06-2022");
        put(sh, 12, "Date", "Details", null, null, "Ref No./Cheque No", "Debit", "Credit", "Balance");
        // newest first, like the export
        put(sh, 13, "02/04/2022", "DEP TFR NEFT*HDFC0000001*N012345678901234*TEST PERSON 0099999999999 AT 01234 BRANCH - NEFT ", null, null, null, "-", "50,000.00", "3,71,617.00");
        put(sh, 14, "31/03/2022", "INTEREST CREDIT - WITHIN SBI ", null, null, null, "-", "21,321.00", "3,21,617.00");
        put(sh, 15, "05/04/2021", "DEP TFR SBIYA21095101302410250000-Deposit or Inv 0020000000732 OF Mr. TEST PERSON AT 01234 BRANCH - WITHIN SBI ", null, null, null, "-", "1,50,000.00", "3,00,296.00");
        put(sh, 16, "31/03/2021", "INTEREST CREDIT - WITHIN SBI ", null, null, null, "-", "296.00", "1,50,296.00");
        put(sh, 17, "07/03/2021", "DEP TFR INB PPF ACCOUNT 0020000000732 OF Mr. TEST PERSON AT 01234 BRANCH - WITHIN SBI ", null, null, null, "-", "1,00,000.00", "1,50,000.00");
        put(sh, 18, "06/02/2021", "CHQ TRFR FROM PPF AC 11112222333 0020000000732 OF Mr. TEST PERSON AT 01234 BRANCH - WITHIN SBI 123456", null, null, "123456", "-", "50,000.00", "50,000.00");
        put(sh, 19, "Statement Summary : 06-02-2021 To 10-06-2022");
        put(sh, 20, "Brought Forward", "Dr Count", null, "Total Debits", "Cr Count", "Total Credits", "Closing Balance");
        put(sh, 21, "₹ 0.00", "0", null, "0.00", "6", "3,71,617.00", "3,71,617.00");
        return sh;
    }

    @Test void parsesHeaderRowsAndSummary() {
        Sheet sh = sheet();
        assertThat(PpfXlsxParser.isPpf(sh)).isTrue();
        assertThat(new SbiXlsxParser().supports(sh)).as("savings parser must not take a PPF statement").isFalse();

        PpfStatement p = new PpfXlsxParser().parse(sh);
        assertThat(p.accountNumber()).isEqualTo("11112222333");
        assertThat(p.statementDate()).isEqualTo(LocalDate.of(2022, 6, 10));
        assertThat(p.openDate()).isEqualTo(LocalDate.of(2021, 2, 6));
        assertThat(p.interestRateBps()).isEqualTo(710L);
        assertThat(p.clearBalancePaise()).isEqualTo(371_617_00L);
        assertThat(p.statement().periodFrom()).isEqualTo(LocalDate.of(2021, 2, 6));
        assertThat(StatementValidator.allOk(StatementValidator.validate(p.statement()))).isTrue();

        List<PpfStatement.Entry> e = p.entries();
        assertThat(e).extracting(PpfStatement.Entry::kind).containsExactly("deposit", "deposit", "interest", "deposit", "interest", "deposit");
        assertThat(e.get(0).date()).isEqualTo(LocalDate.of(2021, 2, 6));   // oldest first
        assertThat(e.get(0).sourceChannel()).isEqualTo("CHEQUE");
        assertThat(e.get(0).sourceRef()).isEqualTo("123456");
        assertThat(e.get(1).sourceChannel()).isEqualTo("INB");
        assertThat(e.get(1).sourceAccountLast4()).isEqualTo("0732");
        assertThat(e.get(1).sourceBank()).isEqualTo("SBI");
        assertThat(e.get(3).sourceChannel()).isEqualTo("YONO");
        assertThat(e.get(3).sourceRef()).isEqualTo("SBIYA21095101302410250000");
        assertThat(e.get(5).sourceChannel()).isEqualTo("NEFT");
        assertThat(e.get(5).sourceBank()).isEqualTo("HDFC");
        assertThat(e.get(5).sourceRef()).isEqualTo("N012345678901234");
    }

    @Test void interestFollowsTheFifthOfTheMonthRule() {
        PpfStatement p = new PpfXlsxParser().parse(sheet());
        List<PpfMath.Row> rows = p.entries().stream()
                .map(x -> new PpfMath.Row(x.date(), x.kind(), x.direction(), x.amountPaise(), x.balanceAfterPaise())).toList();
        PpfMath.Summary s = PpfMath.summarize(rows, p.openDate(), p.interestRateBps(), p.statementDate());

        assertThat(s.maturityDate()).isEqualTo(LocalDate.of(2036, 4, 1));
        assertThat(s.depositedPaise()).isEqualTo(350_000_00L);
        assertThat(s.interestPaise()).isEqualTo(21_617_00L);
        assertThat(s.years()).hasSize(3);

        PpfMath.FyRow fy21 = s.years().get(0);   // opened 6 Feb (Feb earns nothing), ₹1L added on 7 Mar (March earns on ₹50k)
        assertThat(fy21.fy()).isEqualTo("2020-21");
        assertThat(fy21.expectedInterestPaise()).isEqualTo(fy21.interestPaise()).isEqualTo(296_00L);
        assertThat(fy21.lostToLateDepositsPaise()).isEqualTo(887_50L);   // one month's interest on ₹1.5L
        PpfMath.FyRow fy22 = s.years().get(1);   // deposit on the 5th counts for April
        assertThat(fy22.expectedInterestPaise()).isEqualTo(fy22.interestPaise()).isEqualTo(21_321_00L);
        assertThat(fy22.impliedRateBps()).isEqualTo(710L);
        assertThat(fy22.lostToLateDepositsPaise()).isZero();

        PpfMath.CurrentYear cy = s.currentYear();
        assertThat(cy.fy()).isEqualTo("2022-23");
        assertThat(cy.monthsElapsed()).isEqualTo(2);
        assertThat(cy.accruedPaise()).isEqualTo(4_397_00L);   // 2 × ₹3,71,617 × 7.1% / 12
        assertThat(cy.limitLeftPaise()).isEqualTo(100_000_00L);
        assertThat(s.lateDeposits()).hasSize(2);
        assertThat(s.xirrPercent()).isBetween(6.5, 7.5);
    }
}
