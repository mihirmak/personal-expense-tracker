-- G-DATA-09: a shared system taxonomy (user_id NULL) plus categories a user adds for themselves.
-- Table rebuild (as V4/V5): the old UNIQUE(name) covered every user, so two people could not both add "Pets".
PRAGMA defer_foreign_keys = ON;
CREATE TABLE cat_copy AS SELECT * FROM categories;
DROP TABLE categories;
CREATE TABLE categories (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  parent_id INTEGER REFERENCES categories(id),
  kind TEXT NOT NULL CHECK (kind IN ('expense','income','other')),
  is_system INTEGER NOT NULL DEFAULT 0,
  user_id INTEGER REFERENCES users(id)
);
INSERT INTO categories (id, name, parent_id, kind, is_system, user_id) SELECT id, name, parent_id, kind, is_system, NULL FROM cat_copy;
DROP TABLE cat_copy;
CREATE UNIQUE INDEX ux_cat_shared_name ON categories(name) WHERE user_id IS NULL;
CREATE UNIQUE INDEX ux_cat_user_name ON categories(user_id, name) WHERE user_id IS NOT NULL;
