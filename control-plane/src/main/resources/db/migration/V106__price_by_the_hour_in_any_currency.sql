-- Prices in every currency (ADR 0066). A price is a whole number of minor units an hour, in its own currency: 24 US cents an
-- hour is 0.4 of a cent a minute, which the first columns, whole paise a minute, can't hold. The old columns stay, rounded
-- up, for the release before and the API's first fields; a trigger keeps the new one right when only the old is written.

ALTER TABLE hosts.price_listings
    ADD COLUMN price_per_hour bigint CHECK (price_per_hour > 0),
    ADD COLUMN currency       text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
-- The host's country, its owner's: the scheduler matches on it, and no renter is ever told which (ADR 0066).
ALTER TABLE hosts.hosts ADD COLUMN country text NOT NULL DEFAULT 'IN' CHECK (country ~ '^[A-Z]{2}$');

ALTER TABLE sessions.sessions
    ADD COLUMN currency           text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD COLUMN max_price_per_hour bigint CHECK (max_price_per_hour > 0),
    ADD COLUMN price_per_hour     bigint CHECK (price_per_hour > 0),
    -- The matched host's own price, when it's in another currency, and the quote the booking locked.
    ADD COLUMN host_price_per_hour bigint CHECK (host_price_per_hour > 0),
    ADD COLUMN host_currency      text CHECK (host_currency ~ '^[A-Z]{3}$'),
    ADD COLUMN fx_quote_id        uuid,
    -- Where the renter lets it run: anywhere, only in their own country, or only in the EU; and their country at booking.
    ADD COLUMN hosts_in           text NOT NULL DEFAULT 'anywhere' CHECK (hosts_in IN ('anywhere', 'my-country', 'eu')),
    ADD COLUMN renter_country     text NOT NULL DEFAULT 'IN' CHECK (renter_country ~ '^[A-Z]{2}$');
ALTER TABLE sessions.attempts
    ADD COLUMN currency            text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD COLUMN price_per_hour      bigint CHECK (price_per_hour > 0),
    ADD COLUMN host_price_per_hour bigint CHECK (host_price_per_hour > 0),
    ADD COLUMN host_currency       text CHECK (host_currency ~ '^[A-Z]{3}$'),
    ADD COLUMN fx_quote_id         uuid;

CREATE FUNCTION hosts.price_the_hour() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.price_per_hour IS NULL
            OR (TG_OP = 'UPDATE' AND NEW.price_paise_per_min <> OLD.price_paise_per_min
                AND NEW.price_per_hour IS NOT DISTINCT FROM OLD.price_per_hour AND NEW.currency = OLD.currency) THEN
        NEW.price_per_hour := NEW.price_paise_per_min::bigint * 60;
        NEW.currency := 'INR';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER price_listings_price_the_hour BEFORE INSERT OR UPDATE ON hosts.price_listings
    FOR EACH ROW EXECUTE FUNCTION hosts.price_the_hour();
UPDATE hosts.price_listings SET price_per_hour = price_paise_per_min::bigint * 60;

CREATE FUNCTION sessions.price_the_hour() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.max_price_per_hour IS NULL THEN
        NEW.max_price_per_hour := NEW.max_price_paise_per_min::bigint * 60;
    END IF;
    IF NEW.price_paise_per_min IS NULL THEN
        NEW.price_per_hour := NULL;
        NEW.host_price_per_hour := NULL;
        NEW.host_currency := NULL;
    ELSIF NEW.price_per_hour IS NULL THEN
        NEW.price_per_hour := NEW.price_paise_per_min::bigint * 60;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sessions_price_the_hour BEFORE INSERT OR UPDATE OF price_paise_per_min ON sessions.sessions
    FOR EACH ROW EXECUTE FUNCTION sessions.price_the_hour();
UPDATE sessions.sessions SET max_price_per_hour = max_price_paise_per_min::bigint * 60,
                             price_per_hour = price_paise_per_min::bigint * 60;

CREATE FUNCTION sessions.price_the_attempts_hour() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.price_per_hour IS NULL THEN
        NEW.price_per_hour := NEW.price_paise_per_min::bigint * 60;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER attempts_price_the_hour BEFORE INSERT ON sessions.attempts
    FOR EACH ROW EXECUTE FUNCTION sessions.price_the_attempts_hour();
UPDATE sessions.attempts SET price_per_hour = price_paise_per_min::bigint * 60;

-- Metering adds minutes up in sixtieths of a minor unit and rounds each charge up; paid_ahead is what that rounding has
-- already paid for, taken off the next one. Nothing, for every price that is a whole number of minor units a minute.
ALTER TABLE metering.metered_sessions
    ADD COLUMN currency   text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD COLUMN paid_ahead bigint NOT NULL DEFAULT 0 CHECK (paid_ahead >= 0);
-- commission_paise has the conversion's margin in it; fx_margin_paise is that part.
ALTER TABLE metering.settlements
    ADD COLUMN currency        text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD COLUMN fx_margin_paise bigint NOT NULL DEFAULT 0 CHECK (fx_margin_paise >= 0);
-- What the host was credited in its own currency (null: the same as host_share_paise), and what's left of its share below a
-- minor unit, in six-thousandths of one, which its next part of the session gets.
ALTER TABLE metering.settlement_parts
    ADD COLUMN host_earned     bigint CHECK (host_earned >= 0),
    ADD COLUMN host_currency   text CHECK (host_currency ~ '^[A-Z]{3}$'),
    ADD COLUMN fx_margin_paise bigint NOT NULL DEFAULT 0 CHECK (fx_margin_paise >= 0),
    ADD COLUMN fx_quote_id     uuid,
    ADD COLUMN carried         bigint NOT NULL DEFAULT 0 CHECK (carried >= 0);
-- contract: minutes an earlier charge was rounded up over settle for nothing, so a settlement and its parts may be zero; the release before writes only more than zero, safe since 9eb39eda
ALTER TABLE metering.settlements DROP CONSTRAINT settlements_amount_paise_check;
ALTER TABLE metering.settlements ADD CONSTRAINT settlements_amount_paise_check CHECK (amount_paise >= 0);
ALTER TABLE metering.settlement_parts DROP CONSTRAINT settlement_parts_amount_paise_check;
ALTER TABLE metering.settlement_parts ADD CONSTRAINT settlement_parts_amount_paise_check CHECK (amount_paise >= 0);
