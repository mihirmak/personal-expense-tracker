package com.mihir.expenses.importers;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** String-side helpers over {@link TxnType}, which is the single source of truth. */
public final class TxnTypes {
    private TxnTypes() {}
    public static final Set<String> ALL = Arrays.stream(TxnType.values()).map(TxnType::code).collect(Collectors.toUnmodifiableSet());

    public static void require(String t) {
        if (!TxnType.isValid(t)) throw new ImportException(422, "Unknown txnType: " + t);
    }
}
