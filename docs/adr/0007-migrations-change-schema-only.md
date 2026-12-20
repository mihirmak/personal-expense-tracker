# ADR 7: Migrations change schema; data repairs are separate, named and reversible

**Status:** accepted (applies from V25; V7, V17, V18 and the Java re-keys V8/V14 predate it)

**Context.** Some early migrations rewrote user rows (re-applying rules, re-keying dedupe values). A data repair that runs automatically on boot against the only copy of the database cannot be previewed or skipped.

**Decision.** A Flyway migration changes structure, views and indexes, plus seed data that the app needs to start. Anything that rewrites a user's rows is a named maintenance task that (1) is run on purpose, (2) takes a verified backup first (`BackupService`), (3) can report what it would change before changing it, and (4) logs what it changed. Migrations are forward-only and never edited once released (Flyway checksums).

**Consequences.** Releases cannot silently alter ledger data. Repairs are slower to ship because they need a command and a dry run.
