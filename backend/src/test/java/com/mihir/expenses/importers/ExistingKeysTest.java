package com.mihir.expenses.importers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** The batched duplicate lookup answers exactly what one query per row used to: per account, across chunk boundaries, null narrations included. */
class ExistingKeysTest {
    @TempDir Path dir;
    JdbcClient jdbc;

    @BeforeEach void schema() {
        jdbc = JdbcClient.create(new SingleConnectionDataSource("jdbc:sqlite:" + dir.resolve("t.db"), true));
        jdbc.sql("CREATE TABLE transactions (id INTEGER PRIMARY KEY, account_id INTEGER, dedupe_key TEXT, raw_description TEXT)").update();
    }

    void txn(long account, String key, String narration) {
        jdbc.sql("INSERT INTO transactions (account_id, dedupe_key, raw_description) VALUES (?,?,?)").params(account, key, narration).update();
    }

    @Test void findsOnlyKeysOfThisAccountAndKeepsTheStoredNarration() {
        txn(1, "k1", "UPI-SWIGGY");
        txn(1, "k2", null);
        txn(2, "k3", "other account");
        Map<String, String> found = ExistingKeys.narrations(jdbc, 1, List.of("k1", "k2", "k3", "k4"));
        assertEquals(2, found.size());
        assertEquals("UPI-SWIGGY", found.get("k1"));
        assertTrue(found.containsKey("k2"));
        assertNull(found.get("k2"));          // present with no narration: still a duplicate
        assertFalse(found.containsKey("k3")); // another account's row is not a duplicate here
        assertFalse(found.containsKey("k4"));
    }

    @Test void spansSeveralChunks() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < ExistingKeys.CHUNK * 2 + 17; i++) {
            keys.add("key-" + i);
            if (i % 3 == 0) txn(7, "key-" + i, "n" + i);
        }
        Map<String, String> found = ExistingKeys.narrations(jdbc, 7, keys);
        long expected = keys.stream().filter(k -> Integer.parseInt(k.substring(4)) % 3 == 0).count();
        assertEquals(expected, found.size());
        assertEquals("n999", found.get("key-999"));
        assertFalse(found.containsKey("key-1000"));
    }

    @Test void emptyAndRepeatedKeysAreHarmless() {
        txn(1, "a", "x");
        assertTrue(ExistingKeys.narrations(jdbc, 1, List.of()).isEmpty());
        assertEquals(1, ExistingKeys.narrations(jdbc, 1, List.of("a", "a", "a")).size());
    }
}
