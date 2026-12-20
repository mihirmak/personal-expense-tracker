-- PPF account statements (SBI .xlsx): the PPF account's own ledger, kept apart from `transactions`.
-- A PPF deposit is already a debit in the savings account it came from; storing the PPF credit as a
-- transaction too would count the money twice. The ledger is the source of truth for the holding
-- (invested, interest, balance); bank rows are only matched against it (reconciliation).

CREATE TABLE ppf_imports (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL REFERENCES users(id),
  investment_id INTEGER REFERENCES investments(id),          -- set at commit (holding found, claimed or created)
  file_name TEXT NOT NULL,
  file_sha256 TEXT NOT NULL UNIQUE,
  account_number_hash TEXT NOT NULL,
  account_number_last4 TEXT NOT NULL,
  statement_date TEXT,
  period_from TEXT, period_to TEXT,
  open_date TEXT,
  interest_rate_bps INTEGER,                                 -- rate printed on the statement (current rate)
  clear_balance_paise INTEGER,
  closing_balance_paise INTEGER,
  rows_parsed INTEGER NOT NULL DEFAULT 0,
  rows_inserted INTEGER NOT NULL DEFAULT 0,
  rows_duplicate INTEGER NOT NULL DEFAULT 0,
  parser_version TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('previewed','committed')),
  preview_json TEXT,
  checks_json TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  committed_at TEXT
);

CREATE TABLE ppf_entries (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  investment_id INTEGER NOT NULL REFERENCES investments(id),
  import_id INTEGER REFERENCES ppf_imports(id),
  entry_date TEXT NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('deposit','interest','withdrawal','loan','loan_repayment')),
  direction TEXT NOT NULL CHECK (direction IN ('credit','debit')),
  amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
  balance_after_paise INTEGER NOT NULL,
  raw_description TEXT NOT NULL,
  bank_ref TEXT,                       -- Ref No./Cheque No column
  source_channel TEXT,                 -- INB | YONO | NEFT | IMPS | RTGS | CHEQUE | CASH | TRANSFER | OTHER
  source_ref TEXT,                     -- UTR / YONO reference / cheque number printed for the deposit
  source_bank TEXT,                    -- SBI for transfers within SBI, else the IFSC's bank code (e.g. HDFC)
  source_account_last4 TEXT,           -- the paying account, when the narration prints it
  dedupe_key TEXT NOT NULL,
  -- reconciliation with the bank row on the other side (debit for a deposit, credit for a withdrawal)
  matched_txn_id INTEGER REFERENCES transactions(id),
  match_method TEXT CHECK (match_method IN ('ref','amount_date','manual')),
  match_locked INTEGER NOT NULL DEFAULT 0,   -- 1 once the user linked/unlinked by hand: automatic matching leaves it alone
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE (investment_id, dedupe_key)
);
CREATE UNIQUE INDEX ux_ppf_matched_txn ON ppf_entries(matched_txn_id) WHERE matched_txn_id IS NOT NULL;
CREATE INDEX ix_ppf_entries_inv_date ON ppf_entries(investment_id, entry_date);

-- Ledger rows are facts from the bank: amounts, dates and balances never change after import.
CREATE TRIGGER ppf_entries_readonly BEFORE UPDATE OF investment_id, entry_date, kind, direction, amount_paise, balance_after_paise, raw_description, dedupe_key ON ppf_entries
BEGIN
  SELECT RAISE(ABORT, 'PPF statement rows are read-only');
END;
