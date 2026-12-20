-- "Flag for review": the user's own reminder to come back to a transaction later.
-- Separate from needs_review (set by the rules and cleared by any edit or rule re-run): this flag
-- stays until the user resolves it. flagged_at IS NOT NULL means flagged; review_note says why.
ALTER TABLE transactions ADD COLUMN flagged_at TEXT;
ALTER TABLE transactions ADD COLUMN review_note TEXT;
CREATE INDEX ix_txn_flagged ON transactions(flagged_at) WHERE flagged_at IS NOT NULL;
