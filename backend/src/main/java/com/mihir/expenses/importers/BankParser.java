package com.mihir.expenses.importers;

import org.apache.poi.ss.usermodel.Sheet;

public interface BankParser {
    /** True when the sheet has this bank's table header. */
    boolean supports(Sheet sheet);
    ParsedStatement parse(Sheet sheet);
}
