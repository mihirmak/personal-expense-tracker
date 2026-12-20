-- A credit from a family holding that is a tax-free gift is income, not a return of money: it gets its own category.
-- (A one-off data repair for the author's own ledger used to live here; it is not part of the repository.
--  Re-categorise such a row by hand in the app: it is remembered as your edit.)
INSERT OR IGNORE INTO categories (name, kind, is_system) VALUES ('Gift (tax-free)', 'income', 1);
