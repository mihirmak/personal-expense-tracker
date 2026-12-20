package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;

import com.mihir.expenses.importers.DedupeKeys;
import org.junit.jupiter.api.Test;

/** Keys are stored in the database and must never change for existing rows: they are pinned to the formula here. */
class DedupeKeysTest {
    @Test void keyFormulaIsPinned() {
        assertThat(DedupeKeys.of(2, "debit", 1200, 26066978L, "670227147014", "2025-07-01"))
                .isEqualTo(DedupeKeys.sha256("2|debit|1200|26066978|670227147014"));
        // no bank ref: the date is part of the key
        assertThat(DedupeKeys.of(2, "credit", 156200, 47599933L, null, "2025-07-02"))
                .isEqualTo(DedupeKeys.sha256("2|credit|156200|47599933||2025-07-02"));
        // narration (banks that pass one) is fingerprinted
        assertThat(DedupeKeys.of(2, "debit", 100, 5000L, "R1", "2025-07-01", "UPI/ Foo-Bar"))
                .isEqualTo(DedupeKeys.sha256("2|debit|100|5000|R1|n:upifoobar"));
    }

    @Test void boxedBalanceGivesTheSameKeyAsPrimitive() {
        Long boxed = 26066978L;
        assertThat(DedupeKeys.of(2, "debit", 1200, boxed, "670227147014", "2025-07-01", null))
                .isEqualTo(DedupeKeys.of(2, "debit", 1200, 26066978L, "670227147014", "2025-07-01"));
    }

    @Test void missingBalanceDoesNotThrowAndIsDistinct() {
        String none = DedupeKeys.of(2, "debit", 1200, (Long) null, "R1", "2025-07-01", null);
        assertThat(none).isEqualTo(DedupeKeys.sha256("2|debit|1200||R1"));
        assertThat(none).isNotEqualTo(DedupeKeys.of(2, "debit", 1200, 0L, "R1", "2025-07-01", null));
    }
}
