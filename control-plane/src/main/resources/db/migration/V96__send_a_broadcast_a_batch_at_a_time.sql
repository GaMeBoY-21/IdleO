-- How far through its people a broadcast being sent has got, by id: each turn sends the next batch, so a restart carries on
-- and one refused email holds up nobody else.
ALTER TABLE support.broadcasts ADD COLUMN last_person uuid;
CREATE INDEX broadcasts_being_sent ON support.broadcasts (send_at) WHERE state = 'sending';
