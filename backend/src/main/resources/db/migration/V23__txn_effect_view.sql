-- G-ARCH-03: the one definition of "how a transaction counts".
-- Every column below says, per transaction, how much it contributes to income / spend / invested / redeemed / returns /
-- family / card bills / self transfers, and whether it is accounted for at all (counted). Money flow, Reports and their
-- drill-downs are SUM ... GROUP BY over this view, so they cannot drift apart. Change a rule here, in one place.
--
-- Rules, in words:
--   * income   = income + interest credits, plus the GAIN of a redemption (never the principal coming back, never family money)
--   * spend    = expenses and fees, net of refunds (debit adds, credit subtracts), unless a card statement already itemises it
--   * invested = investment debits that are not family money and not covered by a card statement
--   * redeemed = the PRINCIPAL part of a redemption credit (all of it while unpaired)
--   * returns  = income/interest credited to a holding, plus the GAIN of a redemption
--   * family   = money sent to / received from a "family" holding (not an investment, not income)
--   * card bills / self transfers are shown separately and never counted as spend or income
-- PRINCIPAL / GAIN come from valid_redemption_pairs (V19); "covered" from card_bill_payments (V15).

CREATE VIEW v_txn_base AS
SELECT t.id AS id,
       a.user_id AS user_id,
       t.account_id AS account_id,
       t.txn_date AS txn_date,
       strftime('%Y-%m', t.txn_date) AS month,
       t.txn_type AS txn_type,
       t.direction AS direction,
       t.amount_paise AS amount_paise,
       t.investment_id AS investment_id,
       (a.kind = 'credit_card') AS on_card,
       COALESCE(t.investment_id IN (SELECT id FROM investments WHERE kind = 'family'), 0) AS is_family,
       -- paise of this row linked to imported card statements (0 when none)
       COALESCE((SELECT SUM(b.amount_paise) FROM card_bill_payments b WHERE b.payment_txn_id = t.id), 0) AS covered_paise,
       -- paise of a redemption that is a return of principal (the whole amount while unpaired, or when it came before the investment)
       CASE WHEN t.txn_type = 'investment_redemption' AND t.direction = 'credit' THEN
         CASE WHEN EXISTS (SELECT 1 FROM valid_redemption_pairs va JOIN transactions ve ON ve.id = va.investment_txn_id
                           WHERE va.redemption_txn_id = t.id AND ve.txn_date > t.txn_date)
              THEN t.amount_paise
              ELSE COALESCE((SELECT SUM(vp.principal_paise) FROM valid_redemption_pairs vp WHERE vp.redemption_txn_id = t.id), t.amount_paise)
         END
       ELSE t.amount_paise END AS principal_paise
FROM transactions t
JOIN accounts a ON a.id = t.account_id
WHERE t.deleted_at IS NULL;

CREATE VIEW v_txn_effect_cols AS
SELECT b.id, b.user_id, b.account_id, b.txn_date, b.month, b.txn_type, b.direction, b.amount_paise, b.investment_id,
       b.on_card, b.is_family, b.covered_paise, b.principal_paise,
       (b.amount_paise - b.principal_paise)                                              AS gain_paise,
       b.amount_paise - b.covered_paise                                                  AS uncovered_paise,
       -- what this row adds to returns / income when it is a redemption: only its gain
       CASE WHEN b.txn_type = 'investment_redemption' THEN b.amount_paise - b.principal_paise ELSE b.amount_paise END AS return_amount_paise,
       -- the row's signed effect on spend: debit +, credit -
       CASE WHEN b.direction = 'debit' THEN b.amount_paise ELSE -b.amount_paise END      AS signed_paise,

       -- membership flags (what the drill-downs list and the counts count)
       CASE WHEN (b.txn_type IN ('income','interest') OR (b.txn_type = 'investment_redemption' AND b.amount_paise - b.principal_paise <> 0 AND NOT b.is_family))
                 AND b.direction = 'credit' THEN 1 ELSE 0 END                            AS is_income,
       CASE WHEN (b.txn_type IN ('expense','fee') OR (b.txn_type = 'refund' AND b.direction = 'credit'))
                 AND NOT (b.direction = 'debit' AND b.covered_paise > 0) THEN 1 ELSE 0 END AS is_spend,
       CASE WHEN b.txn_type = 'investment' AND b.direction = 'debit' AND NOT b.is_family
                 AND NOT (b.direction = 'debit' AND b.covered_paise > 0) THEN 1 ELSE 0 END AS is_invested,
       CASE WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' AND NOT b.is_family THEN 1 ELSE 0 END AS is_redeemed,
       CASE WHEN (b.txn_type IN ('income','interest') OR (b.txn_type = 'investment_redemption' AND b.amount_paise - b.principal_paise <> 0))
                 AND b.direction = 'credit' AND b.investment_id IS NOT NULL AND NOT b.is_family THEN 1 ELSE 0 END AS is_returns,
       CASE WHEN ((b.txn_type = 'investment' AND b.direction = 'debit' AND NOT (b.direction = 'debit' AND b.covered_paise > 0))
                  OR (b.txn_type = 'investment_redemption' AND b.direction = 'credit')) AND b.is_family THEN 1 ELSE 0 END AS is_family_flow,
       CASE WHEN b.txn_type = 'cc_payment' AND b.direction = 'debit' THEN 1 ELSE 0 END   AS is_card_bill,
       CASE WHEN b.txn_type = 'cc_payment' AND b.direction = 'debit' AND b.amount_paise - b.covered_paise > 0 THEN 1 ELSE 0 END AS is_card_bill_uncovered,
       CASE WHEN b.txn_type = 'self_transfer' AND b.direction = 'debit' THEN 1 ELSE 0 END  AS is_self_out,
       CASE WHEN b.txn_type = 'self_transfer' AND b.direction = 'credit' THEN 1 ELSE 0 END AS is_self_in,
       -- the card's own side of a bill payment: not a column (the bank debit shows under card bills) but accounted for
       CASE WHEN b.txn_type = 'cc_payment' AND b.direction = 'credit' AND b.on_card THEN 1 ELSE 0 END AS is_card_payment_received,

       -- amounts per column (0 when the row does not belong to it), so a report is just SUM(column)
       CASE WHEN b.txn_type IN ('income','interest') AND b.direction = 'credit' THEN b.amount_paise
            WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' AND NOT b.is_family THEN b.amount_paise - b.principal_paise
            ELSE 0 END AS income_paise,
       CASE WHEN b.txn_type IN ('expense','fee') AND NOT (b.direction = 'debit' AND b.covered_paise > 0)
                 THEN (CASE b.direction WHEN 'debit' THEN b.amount_paise ELSE -b.amount_paise END)
            WHEN b.txn_type = 'refund' AND b.direction = 'credit' THEN -b.amount_paise
            ELSE 0 END AS spend_paise,
       CASE WHEN b.on_card THEN
              CASE WHEN b.txn_type IN ('expense','fee') AND NOT (b.direction = 'debit' AND b.covered_paise > 0)
                        THEN (CASE b.direction WHEN 'debit' THEN b.amount_paise ELSE -b.amount_paise END)
                   WHEN b.txn_type = 'refund' AND b.direction = 'credit' THEN -b.amount_paise
                   ELSE 0 END
            ELSE 0 END AS card_spend_paise,
       CASE WHEN b.txn_type = 'investment' AND b.direction = 'debit' AND NOT (b.direction = 'debit' AND b.covered_paise > 0) AND NOT b.is_family
            THEN b.amount_paise ELSE 0 END AS invested_paise,
       CASE WHEN b.txn_type = 'investment' AND b.direction = 'debit' AND NOT (b.direction = 'debit' AND b.covered_paise > 0) AND NOT b.is_family AND b.on_card
            THEN b.amount_paise ELSE 0 END AS card_invested_paise,
       CASE WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' AND NOT b.is_family THEN b.principal_paise ELSE 0 END AS redeemed_paise,
       CASE WHEN b.txn_type IN ('income','interest') AND b.direction = 'credit' AND b.investment_id IS NOT NULL AND NOT b.is_family THEN b.amount_paise
            WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' AND NOT b.is_family THEN b.amount_paise - b.principal_paise
            ELSE 0 END AS returns_paise,
       CASE WHEN b.txn_type = 'investment' AND b.direction = 'debit' AND NOT (b.direction = 'debit' AND b.covered_paise > 0) AND b.is_family THEN b.amount_paise
            WHEN b.txn_type = 'investment_redemption' AND b.direction = 'credit' AND b.is_family THEN -b.amount_paise
            ELSE 0 END AS family_paise,
       CASE WHEN b.txn_type = 'cc_payment' AND b.direction = 'debit' THEN b.amount_paise ELSE 0 END AS card_bill_paise,
       CASE WHEN b.txn_type = 'cc_payment' AND b.direction = 'debit' THEN b.covered_paise ELSE 0 END AS card_bill_covered_paise,
       CASE WHEN b.txn_type = 'self_transfer' AND b.direction = 'debit' THEN b.amount_paise ELSE 0 END AS self_out_paise,
       CASE WHEN b.txn_type = 'self_transfer' AND b.direction = 'credit' THEN b.amount_paise ELSE 0 END AS self_in_paise
FROM v_txn_base b;

-- a row is "counted" when it falls in at least one column; the rest is shown as "uncounted" so nothing silently disappears
CREATE VIEW v_txn_effect AS
SELECT e.*,
       CASE WHEN e.is_income + e.is_spend + e.is_invested + e.is_redeemed + e.is_returns + e.is_family_flow
               + e.is_card_bill + e.is_self_out + e.is_self_in + e.is_card_payment_received > 0 THEN 1 ELSE 0 END AS counted
FROM v_txn_effect_cols e;
