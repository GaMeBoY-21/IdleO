-- Phone sign-in (ADR 0068): the country calling code its numbers start with, for the sign-in's country picker and to
-- know which country a number is in. A country gets one when it's made ready to open; India's is 91.
ALTER TABLE markets.markets ADD COLUMN calling_code text CHECK (calling_code ~ '^[1-9][0-9]{0,2}$');
UPDATE markets.markets SET calling_code = '91' WHERE country = 'IN';
