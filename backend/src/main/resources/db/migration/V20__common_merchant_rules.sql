-- Rules for payees that kept arriving uncategorised or mistyped. Seeded, so your own rules and edits still win.
-- They apply to future imports only; nothing already imported changes.
INSERT INTO categorization_rules (priority, match_json, set_txn_type, set_category_id, is_seed) VALUES
  (15, '{"contains_any":["CRED.CLUB@"],"direction":"debit"}', 'cc_payment', (SELECT id FROM categories WHERE name = 'Card bill'), 1),
  (50, '{"contains_any":["CREDIT INTEREST CAPITALISED"],"direction":"credit"}', 'interest', (SELECT id FROM categories WHERE name = 'Interest'), 1),
  (86, '{"counterparty_prefix":"AIRTEL","direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name = 'Bills'), 1),
  (86, '{"contains_any":["SWIGGY","BUNDL TECHNOLOG","INSTAMART","RESTAURANT","CAFE","CATERING","UDUPI","TEA DAY","CHAI ","EGG POINT","ICE CREAM","FOOD POINT","PUCHKA","PARANTHA"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name = 'Food'), 1),
  -- groceries go under Food, as Zepto already does
  (87, '{"contains_any":["SUPERMARK","SUPER MAR","RELIANCE FRESH","RELIANCEFRESH","DMART"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name = 'Food'), 1),
  (88, '{"counterparty_prefix":"AMAZON","direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name = 'Shopping'), 1),
  (88, '{"contains_any":["HAMLEYS","NYKAA"],"direction":"debit"}', 'expense', (SELECT id FROM categories WHERE name = 'Shopping'), 1);
