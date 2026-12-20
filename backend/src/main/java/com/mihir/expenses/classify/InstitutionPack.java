package com.mihir.expenses.classify;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * G-ARCH-05: the institutions the investment linker recognises, as data. The bundled {@code institutions/default.json} is the
 * default; point {@code tracker.institutions-file} (env {@code TRACKER_INSTITUTIONS_FILE}) at your own JSON of the same shape
 * to add or replace banks and brokers without touching Java. A malformed file stops start-up with a clear message.
 */
@Component
public class InstitutionPack {
    /** A bank whose mobile-banking narration carries a fixed-deposit number; holdings are named {@code namePrefix + number}. */
    public record FdBank(String institution, String namePrefix, String narrationPattern) {
        public Pattern pattern() { return Pattern.compile(narrationPattern); }
    }
    /** A broker identified by a keyword in the narration; money in and out link to one holding named {@code name}. */
    public record Broker(String institution, String name, String keyword) {}
    public record Data(List<FdBank> fds, List<Broker> brokers) {}

    private final Data data;

    public InstitutionPack(ObjectMapper om, @Value("${tracker.institutions-file:}") String file) {
        try (InputStream in = file == null || file.isBlank()
                ? InstitutionPack.class.getResourceAsStream("/institutions/default.json") : Files.newInputStream(Path.of(file))) {
            Data d = om.readValue(in, Data.class);
            for (FdBank f : d.fds()) {
                f.pattern();
                if (f.institution().isBlank() || f.namePrefix().isBlank()) throw new IllegalArgumentException("fd entries need institution and namePrefix");
            }
            for (Broker b : d.brokers())
                if (b.keyword().isBlank() || b.name().isBlank() || b.institution().isBlank()) throw new IllegalArgumentException("broker entries need institution, name and keyword");
            this.data = new Data(List.copyOf(d.fds()), List.copyOf(d.brokers()));
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Institution pack is invalid" + (file == null || file.isBlank() ? "" : " (" + file + ")") + ": " + e.getMessage(), e);
        }
    }

    public List<FdBank> fds() { return data.fds(); }
    public List<Broker> brokers() { return data.brokers(); }
}
