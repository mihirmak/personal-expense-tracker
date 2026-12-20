-- 1. PPF ledger rows may move between holdings (bookkeeping); the bank facts stay read-only.
DROP TRIGGER ppf_entries_readonly;
CREATE TRIGGER ppf_entries_readonly BEFORE UPDATE OF entry_date, kind, direction, amount_paise, balance_after_paise, raw_description ON ppf_entries
BEGIN
  SELECT RAISE(ABORT, 'PPF statement rows are read-only');
END;

-- 2. Dedupe key no longer includes the holding id (the UNIQUE (investment_id, dedupe_key) already scopes it),
--    so rows keep their key when they move to another holding.
UPDATE ppf_entries SET dedupe_key = entry_date || '|' || direction || '|' || amount_paise || '|' || balance_after_paise;

-- 3. A PPF import that created its own holding ("SBI PPF ••1234") while the user already had one: merge it into the
--    holding that the matched bank rows are linked to (the user's existing PPF holding), then remove it.
CREATE TABLE v11_merge AS
SELECT s.id AS src, s.external_ref_hash AS ref_hash, s.external_ref_last4 AS last4, s.opened_on, s.interest_rate_bps, s.maturity_date,
       (SELECT t.investment_id FROM ppf_entries e JOIN transactions t ON t.id = e.matched_txn_id
         WHERE e.investment_id = s.id AND t.investment_id IS NOT NULL AND t.investment_id <> s.id
           AND t.investment_id IN (SELECT id FROM investments WHERE user_id = s.user_id)
         GROUP BY t.investment_id ORDER BY COUNT(*) DESC LIMIT 1) AS dst
FROM investments s
WHERE s.kind = 'ppf' AND s.source = 'statement_summary' AND EXISTS (SELECT 1 FROM ppf_entries e WHERE e.investment_id = s.id);
DELETE FROM v11_merge WHERE dst IS NULL;

DELETE FROM ppf_entries WHERE investment_id IN (SELECT src FROM v11_merge) AND EXISTS (
  SELECT 1 FROM ppf_entries d JOIN v11_merge m ON m.dst = d.investment_id
  WHERE m.src = ppf_entries.investment_id AND d.dedupe_key = ppf_entries.dedupe_key);
UPDATE ppf_entries SET investment_id = (SELECT dst FROM v11_merge WHERE src = ppf_entries.investment_id) WHERE investment_id IN (SELECT src FROM v11_merge);
UPDATE ppf_imports SET investment_id = (SELECT dst FROM v11_merge WHERE src = ppf_imports.investment_id) WHERE investment_id IN (SELECT src FROM v11_merge);
INSERT OR IGNORE INTO investment_valuations (investment_id, as_of_date, value_paise, source, import_id)
  SELECT m.dst, v.as_of_date, v.value_paise, v.source, v.import_id FROM investment_valuations v JOIN v11_merge m ON m.src = v.investment_id;
DELETE FROM investment_valuations WHERE investment_id IN (SELECT src FROM v11_merge);
UPDATE transactions SET investment_id = (SELECT dst FROM v11_merge WHERE src = transactions.investment_id) WHERE investment_id IN (SELECT src FROM v11_merge);
UPDATE categorization_rules SET set_investment_id = (SELECT dst FROM v11_merge WHERE src = categorization_rules.set_investment_id) WHERE set_investment_id IN (SELECT src FROM v11_merge);
INSERT OR IGNORE INTO investment_holdings_detail (investment_id, symbol_or_company)
  SELECT m.dst, d.symbol_or_company FROM investment_holdings_detail d JOIN v11_merge m ON m.src = d.investment_id;
DELETE FROM investment_holdings_detail WHERE investment_id IN (SELECT src FROM v11_merge);

-- the existing holding takes over the account number and the statement's terms
DELETE FROM investments WHERE id IN (SELECT src FROM v11_merge);
UPDATE investments SET
  external_ref_hash = (SELECT ref_hash FROM v11_merge WHERE dst = investments.id),
  external_ref_last4 = (SELECT last4 FROM v11_merge WHERE dst = investments.id),
  opened_on = COALESCE((SELECT opened_on FROM v11_merge WHERE dst = investments.id), opened_on),
  interest_rate_bps = COALESCE((SELECT interest_rate_bps FROM v11_merge WHERE dst = investments.id), interest_rate_bps),
  maturity_date = COALESCE((SELECT maturity_date FROM v11_merge WHERE dst = investments.id), maturity_date)
WHERE id IN (SELECT dst FROM v11_merge);
DROP TABLE v11_merge;
