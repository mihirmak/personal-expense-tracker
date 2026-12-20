package com.mihir.expenses.importers;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** G-ARCH-06: the enum, the database CHECK constraint and the two frontend lists must name the same types. */
class TxnTypesSyncTest {
    private static final List<String> EXPECTED = Arrays.stream(TxnType.values()).map(TxnType::code).sorted().toList();

    private static List<String> quoted(String s) {
        Matcher m = Pattern.compile("'([a-z_]+)'").matcher(s);
        return m.results().map(r -> r.group(1)).sorted().toList();
    }

    @Test void databaseCheckMatchesTheEnum() throws Exception {
        String v1 = Files.readString(Path.of("src/main/resources/db/migration/V1__init.sql"));
        Matcher m = Pattern.compile("txn_type TEXT NOT NULL DEFAULT 'expense' CHECK \\(txn_type IN \\(([^)]*)\\)").matcher(v1);
        assertThat(m.find()).isTrue();
        assertThat(quoted(m.group(1))).isEqualTo(EXPECTED);
    }

    @Test void frontendListsMatchTheEnum() throws Exception {
        String api = Files.readString(Path.of("../frontend/src/api.ts"));
        Matcher a = Pattern.compile("TXN_TYPES = \\[([^\\]]*)\\]").matcher(api);
        assertThat(a.find()).isTrue();
        assertThat(quoted(a.group(1))).isEqualTo(EXPECTED);
        String types = Files.readString(Path.of("../frontend/src/types.ts"));
        Matcher t = Pattern.compile("export type TxnType = ([^\\n]*)").matcher(types);
        assertThat(t.find()).isTrue();
        assertThat(quoted(t.group(1))).isEqualTo(EXPECTED);
    }
}
