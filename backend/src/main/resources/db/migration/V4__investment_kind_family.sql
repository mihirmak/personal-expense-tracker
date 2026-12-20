-- Adds the 'family' holding kind (money sent to family is tracked like an investment).
-- SQLite cannot alter a CHECK constraint, so the table is rebuilt. Foreign keys stay ON; checking is deferred to commit,
-- by which time the rebuilt table holds the same ids again, so every reference from transactions / valuations / detail is satisfied.
PRAGMA defer_foreign_keys = ON;

CREATE TABLE inv_copy AS SELECT id, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on,
    maturity_date, maturity_amount_paise, interest_rate_bps, opening_invested_paise, status, source, client_request_id, created_at FROM investments;
DROP TABLE investments;

CREATE TABLE investments (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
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
  UNIQUE (kind, institution, external_ref_hash)
);

INSERT INTO investments (id, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on,
    maturity_date, maturity_amount_paise, interest_rate_bps, opening_invested_paise, status, source, client_request_id, created_at)
SELECT id, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on,
    maturity_date, maturity_amount_paise, interest_rate_bps, opening_invested_paise, status, source, client_request_id, created_at FROM inv_copy;
DROP TABLE inv_copy;
CREATE UNIQUE INDEX ux_inv_client_req ON investments(client_request_id) WHERE client_request_id IS NOT NULL;

-- Holdings already created by hand as "Family" while this kind did not exist were stored as 'other'.
UPDATE investments SET kind = 'family' WHERE kind = 'other' AND lower(institution) = 'family' AND lower(name) = 'family';
