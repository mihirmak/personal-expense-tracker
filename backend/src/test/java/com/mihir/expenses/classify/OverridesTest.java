package com.mihir.expenses.classify;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class OverridesTest {
    @Test void sqlFragmentsMatchTheStoredFormat() {
        assertThat(Overrides.hasNot("", "txnType")).isEqualTo("instr(user_overridden_fields, '\"txnType\"') = 0");
        assertThat(Overrides.has("t", "categoryId")).isEqualTo("instr(t.user_overridden_fields, '\"categoryId\"') > 0");
    }

    @Test void fieldNamesCannotCarrySql() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Overrides.has("t", "x') OR 1=1 --"));
    }

    @Test void parseIsForgivingAndModifiable() {
        assertThat(Overrides.parse(null)).isEmpty();
        assertThat(Overrides.parse("")).isEmpty();
        assertThat(Overrides.parse("not json")).isEmpty();
        List<String> l = Overrides.parse("[\"txnType\"]");
        assertThat(l).containsExactly("txnType");
        Overrides.add(l, "categoryId");
        Overrides.add(l, "categoryId");
        assertThat(Overrides.toJson(l)).isEqualTo("[\"txnType\",\"categoryId\"]");
    }

    /** Nobody re-invents the substring test: the storage format stays defined in Overrides only. */
    @Test void noOtherCodeTestsTheColumnDirectly() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<String> offenders = files.filter(p -> p.toString().endsWith(".java") && !p.endsWith("Overrides.java"))
                    .filter(p -> { try { return Files.readString(p).matches("(?s).*instr\\([^)]*user_overridden_fields.*"); } catch (IOException e) { return false; } })
                    .map(Path::toString).toList();
            assertThat(offenders).as("use Overrides.has / hasNot instead of instr(user_overridden_fields, ...)").isEmpty();
        }
    }
}
