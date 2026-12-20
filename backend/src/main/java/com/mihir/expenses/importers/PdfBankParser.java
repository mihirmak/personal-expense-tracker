package com.mihir.expenses.importers;

import com.mihir.expenses.importers.pdf.PdfPage;
import java.util.List;

/** PDF counterpart of {@link BankParser}: works on the extracted pages, not on PDFBox objects. */
public interface PdfBankParser {
    /** True when the pages contain this bank's transaction table. */
    boolean supports(List<PdfPage> pages);
    ParsedStatement parse(List<PdfPage> pages);
}
