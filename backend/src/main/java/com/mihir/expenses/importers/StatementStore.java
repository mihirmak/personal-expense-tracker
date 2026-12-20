package com.mihir.expenses.importers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * G-DATA-05: optional content-addressed copy of every uploaded statement ({@code <sha256>}), so a parser fix can be re-run
 * against the original file. Off by default because the files hold the full statement in clear (see G-SEC-03); turn on with
 * {@code tracker.retain-statements=true}. The bytes are stored exactly as uploaded (a password-protected PDF stays protected).
 */
@Component
public class StatementStore {
    private final boolean enabled;
    private final Path dir;

    public StatementStore(@Value("${tracker.retain-statements:false}") boolean enabled,
                          @Value("${tracker.statements-dir:${user.home}/.expense-tracker/statements}") String dir) {
        this.enabled = enabled;
        this.dir = Path.of(dir);
    }

    public boolean enabled() { return enabled; }

    /** Keeps the file under its hash; a second save of the same bytes is a no-op. Never throws into the import. */
    public void save(String sha256, byte[] bytes) {
        if (!enabled || !sha256.matches("[0-9a-f]{64}")) return;
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(sha256);
            if (Files.exists(target)) return;
            Path tmp = Files.createTempFile(dir, "upload", ".tmp");
            try {
                Files.write(tmp, bytes);
                try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) { }
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException e) {
            org.slf4j.LoggerFactory.getLogger(StatementStore.class).warn("could not retain statement {}: {}", sha256, e.toString());
        }
    }

    public Optional<byte[]> load(String sha256) {
        if (!sha256.matches("[0-9a-f]{64}")) return Optional.empty();
        Path p = dir.resolve(sha256);
        try { return Files.exists(p) ? Optional.of(Files.readAllBytes(p)) : Optional.empty(); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
