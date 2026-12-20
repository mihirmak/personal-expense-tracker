CREATE TABLE accounts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  institution TEXT NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('savings','cash','credit_card')),
  display_name TEXT NOT NULL,
  account_number_last4 TEXT,
  account_number_hash TEXT,
  currency TEXT NOT NULL DEFAULT 'INR',
  opened_on TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);
CREATE UNIQUE INDEX ux_accounts_inst_hash ON accounts(institution, account_number_hash) WHERE account_number_hash IS NOT NULL;

CREATE TABLE categories (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL UNIQUE,
  parent_id INTEGER REFERENCES categories(id),
  kind TEXT NOT NULL CHECK (kind IN ('expense','income','other')),
  is_system INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE counterparties (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  display_name TEXT NOT NULL,
  kind TEXT CHECK (kind IN ('merchant','person')),
  default_category_id INTEGER REFERENCES categories(id)
);
CREATE TABLE counterparty_aliases (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  counterparty_id INTEGER NOT NULL REFERENCES counterparties(id),
  bank TEXT NOT NULL,
  name_prefix TEXT NOT NULL,
  vpa_fragment TEXT
);
CREATE INDEX ix_alias_lookup ON counterparty_aliases(bank, name_prefix);

CREATE TABLE statement_imports (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id),
  bank TEXT NOT NULL,
  file_name TEXT NOT NULL,
  file_sha256 TEXT NOT NULL UNIQUE,
  file_format TEXT NOT NULL CHECK (file_format IN ('xls','xlsx','pdf')),
  period_from TEXT, period_to TEXT,
  opening_balance_paise INTEGER, closing_balance_paise INTEGER,
  stated_dr_count INTEGER, stated_cr_count INTEGER,
  stated_debits_paise INTEGER, stated_credits_paise INTEGER,
  rows_parsed INTEGER NOT NULL DEFAULT 0,
  rows_inserted INTEGER NOT NULL DEFAULT 0,
  rows_duplicate INTEGER NOT NULL DEFAULT 0,
  rows_flagged INTEGER NOT NULL DEFAULT 0,
  parser_version TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('previewed','committed','failed')),
  preview_json TEXT,
  error_details TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  committed_at TEXT
);

CREATE TABLE investments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  kind TEXT NOT NULL CHECK (kind IN ('fd','rd','ppf','ssa','stocks','mutual_fund','nps','broker_cash','other')),
  institution TEXT NOT NULL,
  name TEXT NOT NULL,
  external_ref_hash TEXT NOT NULL DEFAULT '',
  external_ref_last4 TEXT,
  funding_account_id INTEGER REFERENCES accounts(id),
  opened_on TEXT,
  maturity_date TEXT,
  maturity_amount_paise INTEGER,
  interest_rate_bps INTEGER,
  opening_invested_paise INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active','matured','closed')),
  source TEXT NOT NULL CHECK (source IN ('auto_bank','statement_summary','manual')),
  client_request_id TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  UNIQUE (kind, institution, external_ref_hash)
);
CREATE UNIQUE INDEX ux_inv_client_req ON investments(client_request_id) WHERE client_request_id IS NOT NULL;

CREATE TABLE investment_holdings_detail (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  investment_id INTEGER NOT NULL REFERENCES investments(id),
  symbol_or_company TEXT NOT NULL,
  UNIQUE (investment_id, symbol_or_company)
);

CREATE TABLE investment_valuations (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  investment_id INTEGER NOT NULL REFERENCES investments(id),
  as_of_date TEXT NOT NULL,
  value_paise INTEGER NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('statement_summary','manual')),
  import_id INTEGER REFERENCES statement_imports(id),
  client_request_id TEXT,
  UNIQUE (investment_id, as_of_date, source)
);
CREATE UNIQUE INDEX ux_val_client_req ON investment_valuations(client_request_id) WHERE client_request_id IS NOT NULL;

CREATE TABLE transactions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account_id INTEGER NOT NULL REFERENCES accounts(id),
  source TEXT NOT NULL CHECK (source IN ('bank_import','manual')),
  import_id INTEGER REFERENCES statement_imports(id),
  txn_date TEXT NOT NULL,
  value_date TEXT,
  amount_paise INTEGER NOT NULL CHECK (amount_paise > 0),
  direction TEXT NOT NULL CHECK (direction IN ('debit','credit')),
  balance_after_paise INTEGER,
  raw_description TEXT,
  bank_ref TEXT,
  channel TEXT NOT NULL DEFAULT 'OTHER' CHECK (channel IN ('UPI','UPI_AUTOPAY','NEFT','IMPS','RTGS','ACH','BILLPAY','FD','YONO_TRF','ATM','CASH','OTHER')),
  upi_rrn TEXT,
  counterparty_name TEXT,
  counterparty_vpa TEXT,
  counterparty_bank_ifsc TEXT,
  upi_note TEXT,
  counterparty_id INTEGER REFERENCES counterparties(id),
  counterparty_kind TEXT CHECK (counterparty_kind IN ('merchant','person')),
  txn_type TEXT NOT NULL DEFAULT 'expense' CHECK (txn_type IN ('expense','income','refund','self_transfer','cc_payment','investment','investment_redemption','fee','interest')),
  category_id INTEGER REFERENCES categories(id),
  needs_review INTEGER NOT NULL DEFAULT 0,
  is_recurring INTEGER NOT NULL DEFAULT 0,
  transfer_group_id TEXT,
  investment_id INTEGER REFERENCES investments(id),
  description TEXT,
  user_overridden_fields TEXT NOT NULL DEFAULT '[]',
  dedupe_key TEXT,
  client_request_id TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  deleted_at TEXT
);
CREATE UNIQUE INDEX ux_txn_dedupe ON transactions(account_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE UNIQUE INDEX ux_txn_client_req ON transactions(client_request_id) WHERE client_request_id IS NOT NULL;
CREATE INDEX ix_txn_date ON transactions(txn_date);
CREATE INDEX ix_txn_rrn ON transactions(upi_rrn);
CREATE INDEX ix_txn_group ON transactions(transfer_group_id);

-- Bank facts on imported rows are read-only; only txn_type, description, category_id (and
-- bookkeeping columns such as needs_review, transfer_group_id, investment_id) may change.
CREATE TRIGGER trg_lock_bank_rows BEFORE UPDATE ON transactions
WHEN OLD.source = 'bank_import' AND (
     NEW.account_id IS NOT OLD.account_id OR NEW.source IS NOT OLD.source
  OR NEW.import_id IS NOT OLD.import_id OR NEW.txn_date IS NOT OLD.txn_date
  OR NEW.value_date IS NOT OLD.value_date OR NEW.amount_paise IS NOT OLD.amount_paise
  OR NEW.direction IS NOT OLD.direction OR NEW.balance_after_paise IS NOT OLD.balance_after_paise
  OR NEW.raw_description IS NOT OLD.raw_description OR NEW.bank_ref IS NOT OLD.bank_ref
  OR NEW.channel IS NOT OLD.channel OR NEW.upi_rrn IS NOT OLD.upi_rrn
  OR NEW.counterparty_name IS NOT OLD.counterparty_name OR NEW.counterparty_vpa IS NOT OLD.counterparty_vpa
  OR NEW.counterparty_bank_ifsc IS NOT OLD.counterparty_bank_ifsc OR NEW.upi_note IS NOT OLD.upi_note
  OR NEW.dedupe_key IS NOT OLD.dedupe_key)
BEGIN
  SELECT RAISE(ABORT, 'imported amounts and bank fields are read-only');
END;

-- Imported rows can never be deleted individually (roll back the whole import instead).
CREATE TRIGGER trg_no_delete_bank_rows BEFORE DELETE ON transactions
WHEN OLD.source = 'bank_import'
BEGIN
  SELECT RAISE(ABORT, 'imported rows cannot be deleted');
END;

CREATE TABLE transaction_edits (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  transaction_id INTEGER NOT NULL REFERENCES transactions(id),
  field TEXT NOT NULL,
  old_value TEXT,
  new_value TEXT,
  edited_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);

CREATE TABLE categorization_rules (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  priority INTEGER NOT NULL,
  match_json TEXT NOT NULL,
  set_txn_type TEXT,
  set_category_id INTEGER REFERENCES categories(id),
  set_counterparty_id INTEGER REFERENCES counterparties(id),
  weak INTEGER NOT NULL DEFAULT 0,
  is_seed INTEGER NOT NULL DEFAULT 0
);

INSERT INTO accounts (institution, kind, display_name, account_number_last4) VALUES ('CASH', 'cash', 'Cash', NULL);
