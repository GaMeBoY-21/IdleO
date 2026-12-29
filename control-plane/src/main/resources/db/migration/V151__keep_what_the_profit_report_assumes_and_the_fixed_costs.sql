-- The profit report's prices for what we count but no invoice reaches us for, and the fixed costs an admin types each
-- month (ADR 0100). Both append-only: what stands is the latest row for a price, or for a month's item.
CREATE TABLE billing.cost_assumptions (
    id     uuid        PRIMARY KEY,
    price  text        NOT NULL CHECK (price IN ('storage-gb-month', 'storage-million-writes', 'email-thousand',
                                                 'payment-fee-bps', 'payment-fee-gst-bps', 'payout', 'upi-check',
                                                 'pan-check')),
    value  bigint      NOT NULL CHECK (value >= 0),
    note   text        NOT NULL,
    -- Null for the figure this release began with.
    set_by uuid,
    set_at timestamptz NOT NULL
);

CREATE INDEX cost_assumptions_latest ON billing.cost_assumptions (price, set_at DESC, id DESC);

CREATE TABLE billing.fixed_costs (
    id           uuid        PRIMARY KEY,
    month        date        NOT NULL CHECK (extract(day FROM month) = 1),
    item         text        NOT NULL,
    -- 0 takes the item off that month.
    amount_paise bigint      NOT NULL CHECK (amount_paise >= 0),
    note         text        NOT NULL,
    set_by       uuid        NOT NULL,
    set_at       timestamptz NOT NULL
);

CREATE INDEX fixed_costs_latest ON billing.fixed_costs (month DESC, item, set_at DESC, id DESC);

GRANT SELECT, INSERT ON billing.cost_assumptions, billing.fixed_costs TO idleo_application;

-- As read on 30 December 2026, at 92.50 rupees to the dollar; docs/decisions/0100 says where from. A guess says so.
INSERT INTO billing.cost_assumptions (id, price, value, note, set_at) VALUES
    ('01a19b00-0000-7000-8000-000000980001', 'storage-gb-month', 139, 'List price: Cloudflare R2, $0.015 a GB-month', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980002', 'storage-million-writes', 41625, 'List price: Cloudflare R2 class A, $4.50 a million', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980003', 'email-thousand', 3700, 'List price: Resend Pro, $20 for 50,000 emails', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980004', 'payment-fee-bps', 200, 'List price: Razorpay standard plan, 2% of a payment', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980005', 'payment-fee-gst-bps', 1800, 'GST on the fee, 18%', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980006', 'payout', 590, 'A guess of 5 rupees and GST: RazorpayX publishes no fee a payout', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980007', 'upi-check', 354, 'A guess of 3 rupees and GST: RazorpayX publishes no validation fee', '2026-12-30T00:00:00Z'),
    ('01a19b00-0000-7000-8000-000000980008', 'pan-check', 0, 'Checked by hand: no provider yet', '2026-12-30T00:00:00Z');
