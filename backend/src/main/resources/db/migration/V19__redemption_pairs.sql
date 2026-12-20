-- Each redemption is paired with the investment entries whose principal it repays.
-- A redemption's returns = its amount - the principal it is paired with (negative on a loss).
CREATE TABLE redemption_pairs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  redemption_txn_id INTEGER NOT NULL REFERENCES transactions(id) ON DELETE CASCADE,
  investment_id INTEGER NOT NULL REFERENCES investments(id) ON DELETE CASCADE,
  investment_txn_id INTEGER REFERENCES transactions(id) ON DELETE CASCADE,  -- NULL = the holding's opening balance
  principal_paise INTEGER NOT NULL CHECK (principal_paise > 0),
  method TEXT NOT NULL CHECK (method IN ('auto','manual'))
);
CREATE INDEX idx_pairs_redemption ON redemption_pairs(redemption_txn_id);
CREATE INDEX idx_pairs_entry ON redemption_pairs(investment_txn_id);
CREATE INDEX idx_pairs_holding ON redemption_pairs(investment_id);

-- redemptions the user paired or unpaired by hand: automatic pairing leaves them alone
CREATE TABLE redemption_manual (
  redemption_txn_id INTEGER PRIMARY KEY REFERENCES transactions(id) ON DELETE CASCADE
);

-- pairs whose redemption is still a redemption on the same holding (rows can be retyped, moved or deleted later)
CREATE VIEW live_redemption_pairs AS
SELECT p.* FROM redemption_pairs p
JOIN transactions r ON r.id = p.redemption_txn_id
JOIN investments i ON i.id = p.investment_id
WHERE r.deleted_at IS NULL AND r.txn_type = 'investment_redemption' AND r.direction = 'credit' AND r.investment_id = p.investment_id
  AND i.kind NOT IN ('ppf','family') AND NOT EXISTS (SELECT 1 FROM ppf_entries x WHERE x.investment_id = i.id);

-- and whose investment side still holds. One broken pair unpairs its whole redemption, so returns are never overstated.
CREATE VIEW valid_redemption_pairs AS
SELECT p.* FROM live_redemption_pairs p
WHERE NOT EXISTS (
  SELECT 1 FROM live_redemption_pairs q WHERE q.redemption_txn_id = p.redemption_txn_id AND NOT (
    CASE WHEN q.investment_txn_id IS NULL THEN
      (SELECT opening_invested_paise FROM investments WHERE id = q.investment_id) >=
      (SELECT SUM(s.principal_paise) FROM live_redemption_pairs s WHERE s.investment_id = q.investment_id AND s.investment_txn_id IS NULL)
    ELSE
      EXISTS (SELECT 1 FROM transactions e WHERE e.id = q.investment_txn_id AND e.deleted_at IS NULL
                AND e.txn_type = 'investment' AND e.direction = 'debit' AND e.investment_id = q.investment_id
                AND NOT EXISTS (SELECT 1 FROM card_bill_payments b WHERE b.payment_txn_id = e.id)
                AND e.amount_paise >= (SELECT SUM(s.principal_paise) FROM live_redemption_pairs s WHERE s.investment_txn_id = e.id))
    END));
