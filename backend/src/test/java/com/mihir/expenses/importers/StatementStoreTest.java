package com.mihir.expenses.importers;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StatementStoreTest {
    @Test void offByDefaultKeepsNothing(@TempDir Path dir) throws Exception {
        StatementStore s = new StatementStore(false, dir.toString());
        String sha = DedupeKeys.sha256(new byte[] {1, 2});
        s.save(sha, new byte[] {1, 2});
        assertThat(s.load(sha)).isEmpty();
        try (var files = Files.list(dir)) { assertThat(files.count()).isZero(); }
    }

    @Test void whenOnKeepsTheExactBytesOnceAndRefusesOddNames(@TempDir Path dir) {
        StatementStore s = new StatementStore(true, dir.toString());
        byte[] b = {9, 8, 7};
        String sha = DedupeKeys.sha256(b);
        s.save(sha, b);
        s.save(sha, b);
        assertThat(s.load(sha)).contains(b);
        s.save("../escape", b);
        assertThat(s.load("../escape")).isEmpty();
    }
}
