-- G-ARCH-03 (part 2): the investments page uses the same transaction rules as Money flow and Reports.
-- v_holding_txn is "a live transaction as a holding sees it". It differs from v_txn_effect in one deliberate way: family holdings
-- are listed on the Investments page like any other, so nothing here excludes them (Money flow shows family money on its own line).
--   h_invested  investment debit not already itemised on a card statement
--   h_redeemed  redemption credit (principal_paise = the principal part, whole amount while unpaired / advance)
--   h_returns   income / interest credit, or a redemption credit that brought a gain; return_amount_paise = what it adds to returns
CREATE VIEW v_holding_txn AS
SELECT b.id, b.user_id, b.account_id, b.investment_id, b.txn_date, b.txn_type, b.direction, b.amount_paise,
       b.covered_paise, b.principal_paise,
       (b.amount_paise - b.principal_paise) AS gain_paise,
       CASE WHEN b.txn_type = 'investment_redemption' THEN b.amount_paise - b.principal_paise ELSE b.amount_paise END AS return_amount_paise,
       CASE WHEN b.txn_type = 'investment' AND b.direction = 'debit' AND NOT (b.direction = 'debit' AND b.covered_paise > 0) THEN 1 ELSE 0 END AS h_invested,
       CASE WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' THEN 1 ELSE 0 END AS h_redeemed,
       CASE WHEN (b.txn_type IN ('income', 'interest') OR (b.txn_type = 'investment_redemption' AND b.amount_paise - b.principal_paise <> 0))
                 AND b.direction = 'credit' THEN 1 ELSE 0 END AS h_returns
FROM v_txn_base b
WHERE b.investment_id IS NOT NULL;
