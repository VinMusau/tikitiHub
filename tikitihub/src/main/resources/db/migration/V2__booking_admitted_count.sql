-- One QR code per booking admits up to `quantity` people, one scan each (issue #18).
-- A booking stays PURCHASED until everyone is in, then becomes REDEEMED.
ALTER TABLE bookings ADD COLUMN admitted_count int NOT NULL DEFAULT 0;

-- Bookings already redeemed under the old rule let the whole group in on one scan.
UPDATE bookings SET admitted_count = quantity WHERE status = 'REDEEMED';
