-- G-PERF-01: indexes for the access paths the reports and lists actually use.
-- Purely additive (no data change); IF NOT EXISTS so it is safe on any database state.

-- list/report filters: "this account, this period" and "everything for this holding"
CREATE INDEX IF NOT EXISTS ix_txn_account_date ON transactions(account_id, txn_date);
CREATE INDEX IF NOT EXISTS ix_txn_investment   ON transactions(investment_id) WHERE investment_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS ix_txn_category     ON transactions(category_id)   WHERE category_id IS NOT NULL;

-- import history, rollback (G-DATA-01) and "what did this file add"
CREATE INDEX IF NOT EXISTS ix_txn_import       ON transactions(import_id)     WHERE import_id IS NOT NULL;

-- the review queue is a small, hot subset of a large table
CREATE INDEX IF NOT EXISTS ix_txn_needs_review ON transactions(txn_date)      WHERE needs_review = 1 AND deleted_at IS NULL;

-- audit trail per transaction; valuations per holding by date
CREATE INDEX IF NOT EXISTS ix_txn_edits_txn    ON transaction_edits(transaction_id);
CREATE INDEX IF NOT EXISTS ix_val_inv_date     ON investment_valuations(investment_id, as_of_date);

-- every query is scoped to a user through its accounts / holdings
CREATE INDEX IF NOT EXISTS ix_accounts_user    ON accounts(user_id);
CREATE INDEX IF NOT EXISTS ix_inv_user         ON investments(user_id);

-- refresh planner statistics so the new indexes are picked up straight away
ANALYZE;
