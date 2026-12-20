-- Credit-card statements (HDFC .xls). The purchases are ordinary rows in `transactions` (account kind 'credit_card'),
-- so types, categories, descriptions, investment tags and reports work on them like on any other row.
-- A savings-account payment is linked to the statement it settles (card_bill_payments). A linked payment is covered by the
-- itemised card rows and must not be counted again as spend (or anything else); see CardCoverage.

CREATE TABLE card_statements (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  import_id INTEGER NOT NULL UNIQUE REFERENCES statement_imports(id),
  account_id INTEGER NOT NULL REFERENCES accounts(id),       -- the card
  statement_date TEXT NOT NULL,
  due_date TEXT,
  opening_paise INTEGER NOT NULL,
  credits_paise INTEGER NOT NULL,
  purchases_paise INTEGER NOT NULL,
  finance_paise INTEGER NOT NULL DEFAULT 0,
  total_due_paise INTEGER NOT NULL,                          -- as printed (HDFC rounds to whole rupees)
  calc_due_paise INTEGER NOT NULL,                           -- opening - credits + purchases + finance charges, to the paisa
  min_due_paise INTEGER,
  credit_limit_paise INTEGER,
  UNIQUE (account_id, statement_date)
);

ALTER TABLE transactions ADD COLUMN card_statement_id INTEGER REFERENCES card_statements(id);
CREATE INDEX ix_txn_card_statement ON transactions(card_statement_id);

-- card-statement preview data (card, dates, summary) next to the preview rows
ALTER TABLE statement_imports ADD COLUMN card_meta_json TEXT;

-- the link: a savings-account payment -> the statement it settles. amount allows part payments, overpayments and one payment for two statements.
CREATE TABLE card_bill_payments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  statement_id INTEGER NOT NULL REFERENCES card_statements(id),
  payment_txn_id INTEGER NOT NULL REFERENCES transactions(id),   -- the savings debit
  amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
  method TEXT NOT NULL CHECK (method IN ('card_no','amount_date','manual')),
  match_locked INTEGER NOT NULL DEFAULT 0,                       -- 1 for links made by hand: automatic matching leaves them alone
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE (statement_id, payment_txn_id)
);
CREATE INDEX ix_cbp_payment ON card_bill_payments(payment_txn_id);

-- a savings payment paired with the card's own "CREDIT CARD PAYMENT" row (known once the statement carrying it is imported).
-- A payment can be paired without being linked to an imported statement: it paid an older statement that was never imported.
CREATE TABLE card_payment_pairs (
  card_credit_txn_id INTEGER PRIMARY KEY REFERENCES transactions(id),
  payment_txn_id INTEGER NOT NULL UNIQUE REFERENCES transactions(id)
);

-- payments the user unlinked by hand: never auto-linked again
CREATE TABLE card_payment_ignored (
  txn_id INTEGER PRIMARY KEY REFERENCES transactions(id)
);
