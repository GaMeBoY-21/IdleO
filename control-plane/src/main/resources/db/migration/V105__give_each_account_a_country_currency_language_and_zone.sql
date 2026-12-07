-- Where each account is and how it reads (ADR 0066): its country, the currency of its wallet and earnings, its language and
-- its time zone. Everyone from before is in India, in INR, in English, on India's time, as is an account the release before
-- makes meanwhile.
ALTER TABLE identity.users
    ADD COLUMN country    text NOT NULL DEFAULT 'IN' CHECK (country ~ '^[A-Z]{2}$'),
    ADD COLUMN currency   text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD COLUMN language   text NOT NULL DEFAULT 'en' CHECK (language ~ '^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$'),
    ADD COLUMN time_zone  text NOT NULL DEFAULT 'Asia/Kolkata' CHECK (length(time_zone) BETWEEN 1 AND 64),
    -- When the person said which country they're in; null until they have.
    ADD COLUMN country_said_at timestamptz,
    -- The country the sign-up's address looked like, when the edge could tell. A signal for a person to weigh, never proof.
    ADD COLUMN sign_up_country text CHECK (sign_up_country ~ '^[A-Z]{2}$');
UPDATE identity.users SET country_said_at = created_at;
CREATE INDEX users_by_country ON identity.users (country);
