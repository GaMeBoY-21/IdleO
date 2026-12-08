-- Payments through more than one provider (ADR 0066): Razorpay in India, in rupees, and Stripe elsewhere. Everything is
-- added with a default that's right for what the release before this one writes.

-- Who took the payment, the tax they added on top of the credit (India's GST is inside the price: none), and the
-- provider's own page, where the person pays, until they have.
ALTER TABLE billing.topups
    ADD COLUMN provider     text   NOT NULL DEFAULT 'razorpay' CHECK (provider IN ('razorpay', 'stripe')),
    ADD COLUMN tax_minor    bigint NOT NULL DEFAULT 0 CHECK (tax_minor >= 0),
    ADD COLUMN checkout_url text,
    ADD CONSTRAINT topups_rupees_are_razorpays CHECK ((provider = 'razorpay') = (currency = 'INR'));

-- The tax that goes back with the credit, so what's sent to the provider is both.
ALTER TABLE billing.refund_parts ADD COLUMN tax_minor bigint NOT NULL DEFAULT 0 CHECK (tax_minor >= 0);

-- The tax inside what's disputed: only the rest is the renter's credit to freeze.
ALTER TABLE billing.chargebacks ADD COLUMN tax_minor bigint NOT NULL DEFAULT 0 CHECK (tax_minor >= 0);

-- A document outside India is in its own currency, with one tax in place of GST's three.
ALTER TABLE billing.invoices ADD COLUMN sales_tax_minor bigint NOT NULL DEFAULT 0 CHECK (sales_tax_minor >= 0);

ALTER TABLE billing.payment_mismatches
    ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');

-- A payment refunded in parts has a credit note for each: only its invoice or receipt is one a top-up. The old constraint
-- counted credit notes too, so a second part was sent back by the provider and never booked by us.
CREATE UNIQUE INDEX invoices_one_per_topup ON billing.invoices (topup_id, kind) WHERE kind <> 'credit_note';
-- contract: the index above keeps the part of it that was right, and neither release reads its name, safe since e0e93f00
ALTER TABLE billing.invoices DROP CONSTRAINT invoices_one_per_topup_and_kind;
