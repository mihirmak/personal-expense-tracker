package com.mihir.expenses.importers;

import java.time.LocalDate;
import java.util.List;

public record ParsedStatement(
        String bank, String format, String accountNumber,
        LocalDate periodFrom, LocalDate periodTo,
        Long openingPaise, Long closingPaise,
        Integer drCount, Integer crCount, Long debitsPaise, Long creditsPaise,
        List<ParsedRow> rows) {}
