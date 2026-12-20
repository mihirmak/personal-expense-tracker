-- Bills: recurring payments (rent, electricity, insurance, card bills ...) tracked per receiver.
-- A bill only *points at* the transactions that paid it (bill_payments); transactions themselves are not changed,
-- so Money flow, Reports and Investments totals are unaffected.

-- Who gets paid. One receiver can have several bills (two electricity meters, rent for two flats); its bills are
-- told apart by amount, and one payment can be split across them.
CREATE TABLE bill_receivers (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL REFERENCES users(id),
  name TEXT NOT NULL,
  notes TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE (user_id, name)
);

-- How a payment to the receiver is recognised in bank / cash rows (any hint matching is enough):
--   counterparty: value = counterparties.id (the name the import resolved, e.g. "TATA POWER")
--   vpa:          value = text found in the UPI id (e.g. "tatapower")
--   text:         value = text found in the narration, payee name or description (e.g. "BESCOM", "CRED CLUB")
CREATE TABLE bill_receiver_hints (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  receiver_id INTEGER NOT NULL REFERENCES bill_receivers(id) ON DELETE CASCADE,
  kind TEXT NOT NULL CHECK (kind IN ('counterparty','vpa','text')),
  value TEXT NOT NULL CHECK (length(trim(value)) > 0),
  UNIQUE (receiver_id, kind, value)
);

CREATE TABLE bills (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL REFERENCES users(id),
  receiver_id INTEGER NOT NULL REFERENCES bill_receivers(id),
  name TEXT NOT NULL,
  frequency TEXT NOT NULL CHECK (frequency IN ('monthly','quarterly','half_yearly','yearly','irregular')),
  due_day INTEGER CHECK (due_day BETWEEN 1 AND 31),          -- day of the month it falls due (last day if the month is shorter)
  anchor_month INTEGER CHECK (anchor_month BETWEEN 1 AND 12), -- quarterly / half-yearly / yearly: a month it falls due in
  expected_amount_paise INTEGER CHECK (expected_amount_paise IS NULL OR expected_amount_paise > 0),   -- NULL: amount varies
  amount_tolerance_pct INTEGER NOT NULL DEFAULT 10 CHECK (amount_tolerance_pct BETWEEN 0 AND 100),
  pay_from_account_id INTEGER REFERENCES accounts(id),       -- usual paying account (tie-breaker only)
  starts_on TEXT,                                            -- no payment is expected before this date
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active','paused','closed')),
  notes TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);
CREATE INDEX ix_bills_user ON bills(user_id);

-- Which transaction paid which bill, for which period, and how much of it (a payment can be split across bills).
-- method 'auto' rows are recomputed by the matcher after every import; 'manual' rows are never touched by it.
CREATE TABLE bill_payments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  bill_id INTEGER NOT NULL REFERENCES bills(id) ON DELETE CASCADE,
  txn_id INTEGER NOT NULL REFERENCES transactions(id),
  period TEXT,                    -- 'YYYY-MM' = first month of the billing period; NULL for irregular bills
  amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
  method TEXT NOT NULL CHECK (method IN ('auto','manual')),
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE (bill_id, txn_id)
);
CREATE INDEX ix_bill_payments_txn ON bill_payments(txn_id);

-- Transactions the user unlinked from a bill: automatic matching leaves them alone until "Automatic" is chosen again.
CREATE TABLE bill_ignored_txns (
  txn_id INTEGER PRIMARY KEY REFERENCES transactions(id),
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);
