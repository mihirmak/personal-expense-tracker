-- Re-apply the rules (after V6) to transactions already imported, the same way RuleEngine classifies a new import.
--  * only rows a rule matches are changed; unmatched rows are left exactly as they are
--  * fields the user set by hand (user_overridden_fields) are never changed
--  * self transfers (matched or own-name) are left to TransferMatcher
--  * review flags are only ever cleared, never added
--  * a holding is only set when the rule names one and the row has none chosen by hand

CREATE TABLE v7_match AS
SELECT t.id AS tid,
       (SELECT r.id FROM categorization_rules r
         WHERE (r.user_id IS NULL OR r.user_id = a.user_id)
           AND (json_extract(r.match_json, '$.channel') IS NULL OR json_extract(r.match_json, '$.channel') = t.channel)
           AND (json_extract(r.match_json, '$.direction') IS NULL OR json_extract(r.match_json, '$.direction') = t.direction)
           AND (json_extract(r.match_json, '$.counterparty') IS NULL
                OR (t.counterparty_name IS NOT NULL AND upper(t.counterparty_name) = upper(json_extract(r.match_json, '$.counterparty'))))
           AND (json_extract(r.match_json, '$.counterparty_prefix') IS NULL
                OR (t.counterparty_name IS NOT NULL AND substr(upper(t.counterparty_name), 1, length(json_extract(r.match_json, '$.counterparty_prefix')))
                                                        = upper(json_extract(r.match_json, '$.counterparty_prefix'))))
           AND NOT EXISTS (SELECT 1 FROM json_each(r.match_json, '$.contains_all') j
                            WHERE instr(upper(COALESCE(t.raw_description, '')), upper(j.value)) = 0)
           AND (json_type(r.match_json, '$.contains_any') IS NULL
                OR EXISTS (SELECT 1 FROM json_each(r.match_json, '$.contains_any') j
                            WHERE instr(upper(COALESCE(t.raw_description, '')), upper(j.value)) > 0))
           AND (json_extract(r.match_json, '$.amount_min') IS NULL OR t.amount_paise >= round(json_extract(r.match_json, '$.amount_min') * 100))
           AND (json_extract(r.match_json, '$.amount_max') IS NULL OR t.amount_paise <= round(json_extract(r.match_json, '$.amount_max') * 100))
         ORDER BY r.priority ASC, r.is_seed ASC, r.id ASC
         LIMIT 1) AS rid
  FROM transactions t JOIN accounts a ON a.id = t.account_id
 WHERE t.source = 'bank_import' AND t.deleted_at IS NULL
   AND t.txn_type <> 'self_transfer' AND t.transfer_group_id IS NULL;

DELETE FROM v7_match WHERE rid IS NULL;

UPDATE transactions
   SET txn_type = CASE WHEN r.set_txn_type IS NOT NULL AND instr(transactions.user_overridden_fields, '"txnType"') = 0
                       THEN r.set_txn_type ELSE transactions.txn_type END,
       category_id = CASE WHEN instr(transactions.user_overridden_fields, '"categoryId"') = 0
                          THEN COALESCE(r.set_category_id, transactions.category_id) ELSE transactions.category_id END,
       investment_id = CASE WHEN r.set_investment_id IS NOT NULL AND instr(transactions.user_overridden_fields, '"investmentId"') = 0
                            THEN r.set_investment_id ELSE transactions.investment_id END,
       needs_review = CASE WHEN r.weak = 0 THEN 0 ELSE transactions.needs_review END,
       updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
  FROM v7_match m JOIN categorization_rules r ON r.id = m.rid
 WHERE transactions.id = m.tid;

DROP TABLE v7_match;

-- Dividends the new rule found (not paid via ACH) go to the "Shares" holding, as InvestmentLinker now does on import.
UPDATE transactions
   SET investment_id = (SELECT i.id FROM investments i JOIN accounts a ON a.user_id = i.user_id
                         WHERE a.id = transactions.account_id AND i.kind = 'stocks' AND i.institution = 'Shares'),
       updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
 WHERE direction = 'credit' AND txn_type = 'income' AND investment_id IS NULL AND deleted_at IS NULL
   AND category_id = (SELECT id FROM categories WHERE name = 'Dividend')
   AND instr(user_overridden_fields, '"investmentId"') = 0
   AND EXISTS (SELECT 1 FROM investments i JOIN accounts a ON a.user_id = i.user_id
                WHERE a.id = transactions.account_id AND i.kind = 'stocks' AND i.institution = 'Shares');
