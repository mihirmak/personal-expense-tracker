-- Rules learned from reviewing real imports, so later imports need far less hand review.
-- New match_json keys (see RuleEngine): contains_any[], amount_min / amount_max (rupees). Rules can now set a holding.
-- Rules are now ordered by priority first (user rules win only at equal priority), so a user rule can run after the
-- seeded ones. All existing user rules have priority 0, so they still run first.

ALTER TABLE categorization_rules ADD COLUMN set_investment_id INTEGER REFERENCES investments(id);

-- ---------------------------------------------------------------- fixes to seeded rules
-- HDFC prints "INTEREST PAID TILL ...", SBI "INTEREST CREDIT"; neither contains "INT.PD", so the old rule never matched.
UPDATE categorization_rules SET match_json = '{"contains_any":["INTEREST PAID TILL","INTEREST CREDIT"],"direction":"credit"}'
 WHERE is_seed = 1 AND priority = 50;
-- Bank charges are always fees: no need to review them.
UPDATE categorization_rules SET weak = 0 WHERE is_seed = 1 AND priority = 60;

-- ---------------------------------------------------------------- new seeded rules (all users)
INSERT INTO categorization_rules (priority, match_json, set_txn_type, set_category_id, weak, is_seed) VALUES
 -- card bills
 (13, '{"contains_all":["ICICI BANK CREDIT CA"],"direction":"debit"}',            'cc_payment', (SELECT id FROM categories WHERE name='Card bill'), 0, 1),
 (14, '{"contains_any":["AUCC.","AUCCPAY@"],"direction":"debit"}',                 'cc_payment', (SELECT id FROM categories WHERE name='Card bill'), 0, 1),
 -- small Zerodha debits are AMC / DP charges, not money added to the broker (must run before priority 21)
 (19, '{"contains_all":["ZERODHA"],"direction":"debit","amount_max":500}',         'fee',        (SELECT id FROM categories WHERE name='Fees'), 0, 1),
 -- dividends paid outside ACH (e.g. "HDFC BANK FINAL DIV", "TATA STEEL LIMITED DIV 24 25"); linked to Shares by the linker
 (32, '{"contains_all":[" DIV"],"channel":"OTHER","direction":"credit"}',          'income',     (SELECT id FROM categories WHERE name='Dividend'), 0, 1),
 -- refunds, cashback and insurance payouts
 (51, '{"contains_any":["UPIRET","UPI/REVERSAL","UPI/REF/","ITDTAX REFUND"],"direction":"credit"}', 'refund', (SELECT id FROM categories WHERE name='Refund'), 0, 1),
 (52, '{"contains_any":["BHIMCASHBACK"],"direction":"credit"}',                    'income',     (SELECT id FROM categories WHERE name='Income Other'), 0, 1),
 (53, '{"counterparty_prefix":"GOOGLE I","direction":"credit"}',                   'income',     (SELECT id FROM categories WHERE name='Income Other'), 0, 1),
 (54, '{"counterparty_prefix":"APPLE ME","direction":"credit"}',                   'income',     (SELECT id FROM categories WHERE name='Income Other'), 0, 1),
 (55, '{"contains_any":["NEW INDIA A","CARE HEALTH INS"],"direction":"credit"}',   'income',     (SELECT id FROM categories WHERE name='Income Other'), 0, 1),
 -- insurance premiums, card AMC, income tax
 (61, '{"contains_any":["PMJJBY","PMSBY","INSURANCE@OKPAYAXIS"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (62, '{"contains_all":["ATMCARDAMC"],"direction":"debit"}',                       'fee',        (SELECT id FROM categories WHERE name='Fees'), 0, 1),
 (63, '{"contains_all":["CBDT"],"direction":"debit"}',                             'fee',        (SELECT id FROM categories WHERE name='Other'), 0, 1),
 -- merchants
 (80, '{"contains_any":["RUTS@","IRUTS","IRCTC","MML3AFC","MMMOCL"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (80, '{"counterparty_prefix":"INDIAN R","direction":"debit"}',                    'expense',    (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (80, '{"counterparty_prefix":"BMTC","direction":"debit"}',                        'expense',    (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (80, '{"counterparty_prefix":"UBER","direction":"debit"}',                        'expense',    (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (80, '{"counterparty_prefix":"BANGALORE METRO","direction":"debit"}',             'expense',    (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (80, '{"counterparty_prefix":"GUJARAT STATE ROAD","direction":"debit"}',          'expense',    (SELECT id FROM categories WHERE name='Transport'), 0, 1),
 (81, '{"contains_any":["ZOMATO","SWIGGY","DOMINOS","ZEPTO","ADYAR ANANDA"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name='Food'), 0, 1),
 (82, '{"contains_any":["MEDICAL","MEDICARE","/ADI MEDI/","PHARMAC","WELLNESS FOREVER","XRAY"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name='Health'), 0, 1),
 (83, '{"contains_any":["NETFLIX","PVR INOX","BOOKMYSHOW"],"direction":"debit"}',  'expense',    (SELECT id FROM categories WHERE name='Entertainment'), 0, 1),
 (84, '{"counterparty_prefix":"BHARTI AIRTEL","direction":"debit"}',               'expense',    (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (84, '{"counterparty_prefix":"VODAFONE IDEA","direction":"debit"}',               'expense',    (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (84, '{"contains_any":["APPLESERVI","/APPLE SE/","LINKEDIN"],"direction":"debit"}', 'expense',  (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (84, '{"contains_any":["MCGM","MUNICIPAL CORP"],"direction":"debit"}',            'expense',    (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (84, '{"counterparty_prefix":"TATA PAY","direction":"debit"}',                    'expense',    (SELECT id FROM categories WHERE name='Bills'), 0, 1),
 (85, '{"contains_any":["FLIPKART","AMAZON@RAP"],"direction":"debit"}',            'expense',    (SELECT id FROM categories WHERE name='Shopping'), 0, 1);

-- (Personal, per-user rules that used to live here are not part of the repository: put your own in local/ and see docs/user-guide.md.)
