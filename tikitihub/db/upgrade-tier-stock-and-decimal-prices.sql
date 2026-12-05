-- Upgrade an existing production database for "tiers own stock, exact prices".
-- Production runs ddl-auto=validate, so the app won't start until this has been applied.
-- Needed only by databases created before this change. Apply it BEFORE the first release with Flyway:
-- Flyway adopts an existing database as version 1 (the post-upgrade schema) without checking it.
-- Run it once, with the old version stopped, after taking a backup. Tested on MySQL 8.4.

-- 1. Check first: events without tiers show 0 tickets after the upgrade (they couldn't be bought before
--    either, since every purchase is for a tier). Add a tier to any listed here, or accept that.
SELECT t.id, t.event_name
FROM tickets t
LEFT JOIN ticket_tiers tt ON tt.ticket_id = t.id
WHERE tt.id IS NULL;

-- 2. Tier prices become exact decimals. Existing values are rounded to cents.
ALTER TABLE ticket_tiers MODIFY price DECIMAL(38,2) NOT NULL;

-- 3. An event's price is now its cheapest tier.
UPDATE tickets t
JOIN (SELECT ticket_id, MIN(price) AS cheapest FROM ticket_tiers GROUP BY ticket_id) m ON m.ticket_id = t.id
SET t.price = m.cheapest;

-- 4. Event-level stock is gone: it is computed from the tiers. The app no longer writes these
--    NOT NULL columns, so they must be dropped or every new event insert fails.
ALTER TABLE tickets DROP COLUMN total_quantity, DROP COLUMN remaining_quantity;

-- 5. Optional: the unused comments feature was removed. The table has never had a write path.
-- DROP TABLE IF EXISTS comments;
