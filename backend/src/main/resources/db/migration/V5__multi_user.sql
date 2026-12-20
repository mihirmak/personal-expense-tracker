-- Multi-user: every account and holding belongs to a user; transactions / imports are scoped through their account.
-- Existing data becomes user 1 (rename it in the app).
PRAGMA defer_foreign_keys = ON;

CREATE TABLE users (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL UNIQUE,
  own_names TEXT NOT NULL DEFAULT '',   -- comma-separated truncated names the user's banks print for them (self-transfer detection)
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);
INSERT INTO users (id, name, own_names) VALUES (1, 'Me', '');

-- (SQLite cannot add a REFERENCES column with a non-NULL default; users.id is enforced by the application)
ALTER TABLE accounts ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1;
DROP INDEX ux_accounts_inst_hash;
CREATE UNIQUE INDEX ux_accounts_user_inst_hash ON accounts(user_id, institution, account_number_hash) WHERE account_number_hash IS NOT NULL;

-- user-made rules belong to one user; seeded rules (user_id NULL) apply to everyone
ALTER TABLE categorization_rules ADD COLUMN user_id INTEGER REFERENCES users(id);
UPDATE categorization_rules SET user_id = 1 WHERE is_seed = 0;

-- investments: the uniqueness key now includes the user (e.g. each user has their own "Zerodha" holding). Table rebuild as in V4.
CREATE TABLE inv_copy AS SELECT * FROM investments;
DROP TABLE investments;
CREATE TABLE investments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id INTEGER NOT NULL DEFAULT 1 REFERENCES users(id),
  kind TEXT NOT NULL CHECK (kind IN ('fd','rd','ppf','ssa','stocks','mutual_fund','nps','broker_cash','family','other')),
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
  UNIQUE (user_id, kind, institution, external_ref_hash)
);
INSERT INTO investments (id, user_id, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on,
    maturity_date, maturity_amount_paise, interest_rate_bps, opening_invested_paise, status, source, client_request_id, created_at)
SELECT id, 1, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on,
    maturity_date, maturity_amount_paise, interest_rate_bps, opening_invested_paise, status, source, client_request_id, created_at FROM inv_copy;
DROP TABLE inv_copy;
CREATE UNIQUE INDEX ux_inv_client_req ON investments(client_request_id) WHERE client_request_id IS NOT NULL;
