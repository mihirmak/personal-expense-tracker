-- G-DATA-01: undo a bad import.
-- Imported rows are protected by triggers (trg_no_delete_bank_rows). A rollback deletes them on purpose, so the delete
-- trigger now stands aside while a single marker row exists in rollback_guard. Only the rollback service inserts that row,
-- inside the same transaction that deletes the rows and removes it again, so it never outlives the rollback.
-- trg_lock_bank_rows (no edits to amounts / dates / descriptions) is unchanged.
CREATE TABLE rollback_guard (id INTEGER PRIMARY KEY CHECK (id = 1));

DROP TRIGGER trg_no_delete_bank_rows;
CREATE TRIGGER trg_no_delete_bank_rows BEFORE DELETE ON transactions
WHEN OLD.source = 'bank_import' AND NOT EXISTS (SELECT 1 FROM rollback_guard)
BEGIN
  SELECT RAISE(ABORT, 'imported rows cannot be deleted');
END;

-- What was undone, so the history of the database stays explainable after the import row itself is gone.
CREATE TABLE import_rollbacks (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL REFERENCES users(id),
  import_id INTEGER NOT NULL,                 -- the deleted statement_imports.id (no FK: that row is gone)
  file_name TEXT NOT NULL,
  bank TEXT NOT NULL,
  period_from TEXT,
  period_to TEXT,
  rows_removed INTEGER NOT NULL,
  edited_rows_removed INTEGER NOT NULL,       -- rows the user had changed by hand: those edits are lost
  rolled_back_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);
