-- Bills: the months a period covers and the month it falls due in are set apart.
-- anchor_month is now always the first month of a period (e.g. 1 = quarters Jan–Mar, Apr–Jun, Jul–Sep, Oct–Dec);
-- due_month_offset says which month of the period it falls due in (0 = first, 1 = second, ...).
-- Existing bills keep their meaning: their periods started in the month they fell due in (offset 0).
ALTER TABLE bills ADD COLUMN due_month_offset INTEGER NOT NULL DEFAULT 0 CHECK (due_month_offset BETWEEN 0 AND 11);
