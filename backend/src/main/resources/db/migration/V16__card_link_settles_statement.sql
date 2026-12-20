-- A card-bill payment is filed under the statement that carries the card's own CREDIT CARD PAYMENT row (statement_id),
-- while settles_statement_id remembers which statement's bill it pays (NULL = the same statement), so unpaid amounts stay right.
ALTER TABLE card_bill_payments ADD COLUMN settles_statement_id INTEGER REFERENCES card_statements(id);
