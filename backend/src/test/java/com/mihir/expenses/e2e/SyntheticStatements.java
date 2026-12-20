package com.mihir.expenses.e2e;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Random;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;

/**
 * G-TEST-05: invented bank statements, laid out like the real exports, so importers can be tested (and tried by hand)
 * without a real statement ever entering the repository. Deterministic for a given seed.
 *
 * <p>By hand: {@code ./gradlew -q test --tests '*SyntheticStatements*'} does nothing; run {@link #main} from your IDE with an
 * output path to get an .xls you can upload in the app (account ending 8491).
 */
public final class SyntheticStatements {
    private SyntheticStatements() {}

    /** An HDFC-style .xls with {@code rows} transactions from 2026-11-01, a valid running balance and a matching summary block. */
    public static byte[] hdfcXls(int rows, long seed) {
        Random rnd = new Random(seed);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd/MM/yy");
        long openingPaise = 100_000_00L;
        long balance = openingPaise, debits = 0, credits = 0;
        int drCount = 0, crCount = 0;
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Sheet 1");
            put(sh, 0, "Account No :00000000012348491   SAMPLE HOLDER");
            put(sh, 1, "Statement From  :  01/11/2026         To  :  30/11/2026");
            put(sh, 3, "********");
            put(sh, 4, "Date", "Narration", "Chq./Ref.No.", "Value Dt", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance");
            put(sh, 5, "********");
            int r = 6;
            for (int i = 0; i < rows; i++) {
                LocalDate d = LocalDate.of(2026, 11, 1).plusDays(i * 29L / Math.max(rows, 1));
                boolean credit = i % 5 == 4;
                long amt = (1 + rnd.nextInt(900_00)) ;   // paise, 0.01 .. 900.00
                if (!credit && amt > balance) amt = balance / 2 + 1;
                String ref = String.format("%016d", 100_000_000_000L + i);
                String narration = credit ? "ACH C- SAMPLE PAYER " + i + "-REF" + i : "UPI-SAMPLE SHOP " + i + "-shop" + i + "@okaxis-UTIB0000553-" + ref.substring(4) + "-UPI";
                balance += credit ? amt : -amt;
                if (credit) { credits += amt; crCount++; } else { debits += amt; drCount++; }
                put(sh, r++, f.format(d), narration, ref, f.format(d), credit ? null : amt / 100.0, credit ? amt / 100.0 : null, balance / 100.0);
            }
            put(sh, r++, "********");
            put(sh, r + 1, "STATEMENT SUMMARY  :-");
            put(sh, r + 2, "Opening Balance", "Dr Count", "Cr Count", "Debits", "Credits", "Closing Bal");
            put(sh, r + 3, openingPaise / 100.0, (double) drCount, (double) crCount, debits / 100.0, credits / 100.0, balance / 100.0);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static void put(Sheet sh, int r, Object... cells) {
        Row row = sh.createRow(r);
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] == null) continue;
            if (cells[i] instanceof Double d) row.createCell(i).setCellValue(d); else row.createCell(i).setCellValue(String.valueOf(cells[i]));
        }
    }

    /** {@code SyntheticStatements <out.xls> [rows] [seed]} */
    public static void main(String[] args) throws IOException {
        Files.write(Path.of(args[0]), hdfcXls(args.length > 1 ? Integer.parseInt(args[1]) : 60, args.length > 2 ? Long.parseLong(args[2]) : 1));
    }
}
