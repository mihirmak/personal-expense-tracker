# ADR 2: One SQLite file, one connection

**Status:** accepted (revisit if a second concurrent user is ever needed)

**Context.** This is a personal tool on one machine. A server database would add setup, a service to keep running and a backup story for no benefit.

**Decision.** SQLite in WAL mode, schema managed by Flyway, a connection pool of size 1. Writers cannot collide because there is only ever one connection, which also lets multi-statement imports run as ordinary transactions without lock handling.

**Consequences.** A long request blocks the others; measured report queries stay under a second at 400,000 rows (`scripts/bench_reports.py`), so this is not a problem at personal scale. The database is a single file, so backup is `VACUUM INTO` plus an integrity check (`BackupService`), and restore is copying a file back (`scripts/restore-backup.sh`). Splitting reads and writes onto separate pools is possible later without changing queries.
