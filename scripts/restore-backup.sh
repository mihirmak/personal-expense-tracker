#!/usr/bin/env bash
# Restore the expense-tracker database from one of its backups.
#
#   scripts/restore-backup.sh                      # list backups, newest first
#   scripts/restore-backup.sh <backup-file-name>   # restore that one
#
# Stop the backend first (Ctrl-C in its terminal). The database you are replacing is not deleted:
# it is kept next to the backups as  replaced-<timestamp>.db  so a wrong choice can be undone.
set -euo pipefail

DB="${TRACKER_DB_PATH:-$HOME/.expense-tracker/expenses.db}"
DIR="${TRACKER_BACKUP_DIR:-$(dirname "$DB")/backups}"

if [[ $# -eq 0 ]]; then
  echo "Backups in $DIR (newest first):"
  ls -1t "$DIR"/expenses-*.db "$DIR"/expenses-*.db.enc 2>/dev/null | while read -r f; do
    printf '  %-48s %8s\n' "$(basename "$f")" "$(du -h "$f" | cut -f1)"
  done
  echo
  echo "Restore with:  $0 <file-name>"
  exit 0
fi

SRC="$DIR/$(basename "$1")"
[[ -f "$SRC" ]] || { echo "No such backup: $SRC" >&2; exit 1; }
command -v sqlite3 >/dev/null || { echo "sqlite3 is required to check the backup first (macOS has it built in)." >&2; exit 1; }

if command -v lsof >/dev/null && [[ -f "$DB" ]] && lsof "$DB" >/dev/null 2>&1; then
  echo "The database is open: stop the backend first, then run this again." >&2
  exit 1
fi

if [[ "$SRC" == *.enc ]]; then
  [[ -n "${TRACKER_BACKUP_PASSPHRASE:-}" ]] || { echo "Encrypted backup: set TRACKER_BACKUP_PASSPHRASE first." >&2; exit 1; }
  command -v openssl >/dev/null || { echo "openssl is required to open an encrypted backup." >&2; exit 1; }
  PLAIN="$(mktemp -t tracker-restore)"; trap 'rm -f "$PLAIN"' EXIT
  openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -md sha256 -pass env:TRACKER_BACKUP_PASSPHRASE -in "$SRC" -out "$PLAIN" \
    || { echo "Could not decrypt (wrong passphrase?)." >&2; exit 1; }
  SRC="$PLAIN"
fi
result="$(sqlite3 "$SRC" 'PRAGMA integrity_check;')"
[[ "$result" == "ok" ]] || { echo "Backup failed its integrity check ($result); not restoring it." >&2; exit 1; }

stamp="$(date +%Y%m%d-%H%M%S)"
mkdir -p "$DIR"
if [[ -f "$DB" ]]; then
  cp "$DB" "$DIR/replaced-$stamp.db"
  echo "Current database kept as $DIR/replaced-$stamp.db"
fi
rm -f "$DB-wal" "$DB-shm"      # leftovers of the old database must not be replayed onto the restored one
cp "$SRC" "$DB"
echo "Restored $(basename "$1") to $DB. Start the backend again."
