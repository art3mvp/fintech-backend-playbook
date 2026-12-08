-- Expand step of an expand/contract change: nullable first, backfill, then enforce.
ALTER TABLE orders ADD COLUMN time_in_force VARCHAR(3);
UPDATE orders SET time_in_force = 'DAY' WHERE time_in_force IS NULL;
ALTER TABLE orders ALTER COLUMN time_in_force SET DEFAULT 'DAY';
ALTER TABLE orders ALTER COLUMN time_in_force SET NOT NULL;
