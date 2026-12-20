-- "PAID VIA SCAPIA PA" is a normal UPI payment made through Scapia, not a card bill.
-- Card-bill rules must look at who was paid (the counterparty), not at any mention in the narration.
UPDATE categorization_rules SET match_json = '{"counterparty_prefix":"SCAPIA","direction":"debit"}'
 WHERE is_seed = 1 AND priority = 11;
UPDATE categorization_rules SET match_json = '{"counterparty_prefix":"CRED CLUB","direction":"debit"}'
 WHERE is_seed = 1 AND priority = 12;

-- Fix rows already imported with the old rule (leave anything the user edited by hand).
UPDATE transactions
   SET txn_type = 'expense',
       category_id = CASE WHEN category_id = (SELECT id FROM categories WHERE name = 'Card bill') THEN NULL ELSE category_id END,
       updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now')
 WHERE source = 'bank_import' AND txn_type = 'cc_payment' AND direction = 'debit'
   AND instr(user_overridden_fields, '"txnType"') = 0
   AND upper(raw_description) NOT LIKE 'IB BILLPAY DR%'
   AND upper(COALESCE(counterparty_name, '')) NOT LIKE 'SCAPIA%'
   AND upper(COALESCE(counterparty_name, '')) NOT LIKE 'CRED CLUB%';
