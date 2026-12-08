-- Payouts through more than one provider (ADR 0066): RazorpayX to a UPI ID in India, and Stripe Connect to a host's own
-- Stripe account elsewhere. Everything is added with a default that's right for what the release before this one writes.

-- Where payouts go. With Stripe Connect, fund_account_id is the host's connected account, checking until Stripe says it can
-- be paid, then active, and suspect while Stripe needs more from them; there's no UPI ID.
ALTER TABLE payouts.methods ADD COLUMN provider text NOT NULL DEFAULT 'razorpayx'
    CHECK (provider IN ('razorpayx', 'stripe-connect'));
CREATE UNIQUE INDEX methods_by_connected_account ON payouts.methods (fund_account_id) WHERE provider = 'stripe-connect';

-- Who paid it: razorpayx_id is that provider's own id for the payout.
ALTER TABLE payouts.payouts
    ADD COLUMN provider text NOT NULL DEFAULT 'razorpayx' CHECK (provider IN ('razorpayx', 'stripe-connect')),
    ADD CONSTRAINT payouts_rupees_are_razorpayxs CHECK ((provider = 'razorpayx') = (currency = 'INR'));

ALTER TABLE payouts.batch_items ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE payouts.mismatches ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');

-- A tax number of any country, sealed as a PAN is: country says whose, and type which of its numbers (PAN, VAT, ABN, EIN).
-- Outside India only a business has to have one, so the name can stand alone: Stripe checks who the person is.
ALTER TABLE payouts.pans
    ADD COLUMN country  text NOT NULL DEFAULT 'IN' CHECK (country ~ '^[A-Z]{2}$'),
    ADD COLUMN tax_type text DEFAULT 'pan' CHECK (tax_type ~ '^[a-z]{2,12}$');
-- contract: a name outside India may have no tax number; the release before writes only PANs and reads only India's, safe since f31b8b9b
ALTER TABLE payouts.pans
    ALTER COLUMN pan_sealed DROP NOT NULL,
    ALTER COLUMN pan_last4 DROP NOT NULL,
    ADD CONSTRAINT pans_whole CHECK (
        (tax_type IS NULL) = (pan_sealed IS NULL) AND (tax_type IS NULL) = (pan_last4 IS NULL)
        AND (country <> 'IN' OR tax_type IS NOT DISTINCT FROM 'pan'));
