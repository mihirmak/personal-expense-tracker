-- Card bill payments worded differently from "CREDIT CARD PAYMENT" were imported as refunds, which subtracted them from spend.
-- Retype them as cc_payment. Rows whose type was set by hand are left alone.
CREATE TEMP TABLE v17_fix AS
SELECT t.id, t.category_id, t.user_overridden_fields,
       -- one payment through Tata carries the same label as card purchases, so it is picked out by date and amount (confirmed by the owner)
       (t.raw_description = 'TATA PAYMENTS LIMITED MUMBAI' AND t.amount_paise = 1399093 AND substr(t.txn_date, 1, 10) = '2026-04-14') AS by_hand
FROM transactions t JOIN accounts a ON a.id = t.account_id
WHERE a.kind = 'credit_card' AND t.direction = 'credit' AND t.txn_type = 'refund' AND instr(t.user_overridden_fields, '"txnType"') = 0
  AND (upper(replace(t.raw_description, ' ', '')) LIKE 'NETBANKINGFUNDSTRANSFER%'
    OR upper(replace(t.raw_description, ' ', '')) LIKE '%PYMTRECD%'
    OR upper(replace(t.raw_description, ' ', '')) LIKE 'BPPYCCPAYMENT%'
    OR (t.raw_description = 'TATA PAYMENTS LIMITED MUMBAI' AND t.amount_paise = 1399093 AND substr(t.txn_date, 1, 10) = '2026-04-14'));

INSERT INTO transaction_edits (transaction_id, field, old_value, new_value)
SELECT id, 'txnType', 'refund', 'cc_payment' FROM v17_fix;

INSERT INTO transaction_edits (transaction_id, field, old_value, new_value)
SELECT f.id, 'categoryId', CAST(f.category_id AS TEXT), CAST(c.id AS TEXT) FROM v17_fix f JOIN categories c ON c.name = 'Card bill'
WHERE f.category_id IS NOT c.id AND instr(f.user_overridden_fields, '"categoryId"') = 0;

UPDATE transactions SET
    txn_type = 'cc_payment',
    category_id = CASE WHEN instr(user_overridden_fields, '"categoryId"') = 0
                       THEN COALESCE((SELECT id FROM categories WHERE name = 'Card bill'), category_id) ELSE category_id END,
    user_overridden_fields = CASE WHEN (SELECT by_hand FROM v17_fix f WHERE f.id = transactions.id)
                                  THEN json_insert(user_overridden_fields, '$[#]', 'txnType') ELSE user_overridden_fields END,
    needs_review = 0,
    updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now')
WHERE id IN (SELECT id FROM v17_fix);

DROP TABLE v17_fix;
