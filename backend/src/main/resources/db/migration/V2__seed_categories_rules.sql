INSERT INTO categories (name, kind, is_system) VALUES
 ('Food','expense',1),('Transport','expense',1),('Rent','expense',1),('Bills','expense',1),
 ('Shopping','expense',1),('Family','expense',1),('Health','expense',1),('Entertainment','expense',1),
 ('Fees','expense',1),('Other','expense',1),
 ('Salary','income',1),('Dividend','income',1),('Interest','income',1),('Refund','income',1),('Income Other','income',1),
 ('Card bill','other',1),('Investment','other',1),('Self transfer','other',1);

-- Seeded bank accounts so the Accounts page shows HDFC and SBI from the start.
INSERT INTO accounts (institution, kind, display_name, account_number_last4) VALUES
 ('HDFC','savings','HDFC Savings','8491'),
 ('SBI','savings','SBI Savings','0732');

-- match_json keys (all must match): channel, direction, contains_all[], counterparty
INSERT INTO categorization_rules (priority, match_json, set_txn_type, set_category_id, weak, is_seed) VALUES
 (10, '{"contains_all":["IB BILLPAY DR"]}',                        'cc_payment', (SELECT id FROM categories WHERE name='Card bill'), 0, 1),
 (11, '{"contains_all":["SCAPIA"],"direction":"debit"}',           'cc_payment', (SELECT id FROM categories WHERE name='Card bill'), 0, 1),
 (12, '{"contains_all":["CRED CLUB"],"direction":"debit"}',        'cc_payment', (SELECT id FROM categories WHERE name='Card bill'), 0, 1),
 (20, '{"contains_all":["FD THROUGH MOBILE"],"direction":"debit"}','investment', (SELECT id FROM categories WHERE name='Investment'), 0, 1),
 (21, '{"contains_all":["ZERODHA"],"direction":"debit"}',          'investment', (SELECT id FROM categories WHERE name='Investment'), 0, 1),
 (22, '{"contains_all":["ZERODHA"],"direction":"credit"}',         'investment_redemption', (SELECT id FROM categories WHERE name='Investment'), 0, 1),
 (30, '{"contains_all":["ACH C-"],"direction":"credit"}',          'income', (SELECT id FROM categories WHERE name='Dividend'), 0, 1),
 (31, '{"contains_all":["NEFT CR","SALARY"],"direction":"credit"}','income', (SELECT id FROM categories WHERE name='Salary'), 0, 1),
 (40, '{"contains_all":["TRANSFER TO FAMILY"],"direction":"debit"}','expense', (SELECT id FROM categories WHERE name='Family'), 0, 1),
 (50, '{"contains_all":["INT.PD","INTEREST"],"direction":"credit"}','interest', (SELECT id FROM categories WHERE name='Interest'), 0, 1),
 (60, '{"contains_all":["CHARGES"],"direction":"debit"}',          'fee', (SELECT id FROM categories WHERE name='Fees'), 1, 1),
 (70, '{"channel":"UPI_AUTOPAY","direction":"debit"}',             'expense', (SELECT id FROM categories WHERE name='Bills'), 0, 1);
