package com.mihir.expenses.investments;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The Investments page must take its transaction rules from v_holding_txn, not restate them in SQL. */
class InvestmentSqlTest {
    @Test
    void listReadsTheSharedView() {
        assertTrue(InvestmentSql.LIST.contains("v_holding_txn"));
        assertFalse(InvestmentSql.LIST.contains("FROM transactions t"), "bank rows must come through v_holding_txn");
        assertFalse(InvestmentSql.LIST.contains("deleted_at"), "the view already excludes deleted rows");
    }

    @Test
    void everyCellHasAFilterAndAnAmount() {
        for (String kind : new String[] {"invested", "redeemed", "returns", "net"}) {
            assertTrue(InvestmentSql.CELL_FILTERS.containsKey(kind), kind);
            for (boolean ranged : new boolean[] {false, true})
                for (boolean ledger : new boolean[] {false, true})
                    assertFalse(InvestmentSql.cellAmount(kind, ranged, ledger).isBlank());
        }
    }

    @Test
    void ledgerWrapperKeepsTheOriginalFilter() {
        String wrapped = InvestmentSql.uncoveredByLedger("t.h_invested = 1");
        assertTrue(wrapped.startsWith("(t.h_invested = 1) AND"));
        assertTrue(wrapped.contains("matched_txn_id = t.id"));
    }
}
