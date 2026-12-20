package com.mihir.expenses.classify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstitutionPackTest {
    @Test void theBundledDefaultKeepsTheBehaviourTheLinkerAlwaysHad() {
        InstitutionPack p = new InstitutionPack(new ObjectMapper(), "");
        assertThat(p.fds()).singleElement().satisfies(f -> {
            assertThat(f.institution()).isEqualTo("HDFC");
            assertThat(f.namePrefix()).isEqualTo("HDFC FD ");
            assertThat(f.pattern().matcher("FD THROUGH MOBILE-50301234567").find()).isTrue();
        });
        assertThat(p.brokers()).singleElement().satisfies(b -> assertThat(b.keyword()).isEqualTo("ZERODHA"));
    }

    @Test void aPersonalFileReplacesTheDefault(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("mine.json");
        Files.writeString(f, "{\"fds\":[{\"institution\":\"SBI\",\"namePrefix\":\"SBI FD \",\"narrationPattern\":\"TDR-(\\\\d+)\"}],"
                + "\"brokers\":[{\"institution\":\"Groww\",\"name\":\"Groww\",\"keyword\":\"GROWW\"}]}");
        InstitutionPack p = new InstitutionPack(new ObjectMapper(), f.toString());
        assertThat(p.fds().get(0).institution()).isEqualTo("SBI");
        assertThat(p.brokers().get(0).keyword()).isEqualTo("GROWW");
    }

    @Test void aBrokenFileStopsStartupWithAClearMessage(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("bad.json");
        Files.writeString(f, "{\"fds\":[{\"institution\":\"SBI\",\"namePrefix\":\"SBI FD \",\"narrationPattern\":\"(\"}],\"brokers\":[]}");
        assertThatThrownBy(() -> new InstitutionPack(new ObjectMapper(), f.toString())).hasMessageContaining("Institution pack is invalid");
    }
}
