package com.mihir.expenses.importers;

import java.util.Arrays;

/** G-ARCH-06: the one list of transaction types. {@link TxnTypesSyncTest} fails if the database CHECK or the frontend lists drift from it. */
public enum TxnType {
    EXPENSE, INCOME, REFUND, SELF_TRANSFER, CC_PAYMENT, INVESTMENT, INVESTMENT_REDEMPTION, FEE, INTEREST;

    /** The stored/wire form, e.g. "self_transfer". */
    public String code() { return name().toLowerCase(); }

    public static boolean isValid(String code) {
        return code != null && Arrays.stream(values()).anyMatch(t -> t.code().equals(code));
    }
}
