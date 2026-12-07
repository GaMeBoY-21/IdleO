-- Money in every currency (ADR 0066). Every amount is a whole number of its currency's minor units (ISO 4217), and every
-- row that holds one says which currency: the columns are still called *_paise, from when there was only INR, and renaming
-- them would break the release before for nothing. A column added with a constant default fills every row at once, so what
-- was there before is INR, and so is what the release before still writes.

ALTER TABLE billing.ledger_entries ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.wallets ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.credit_lots ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.reservations ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.credit_grants ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.credit_refunds ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.refund_parts ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.invoices ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE billing.clawbacks ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE payouts.payouts ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
ALTER TABLE payouts.forfeits ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');

-- contract: a top-up may be in any currency, the ledger's accounts gain three, and an entry's key gains its currency under the same name; the release before writes only INR and only accounts both lists allow, safe since 9eb39eda
ALTER TABLE billing.topups DROP CONSTRAINT topups_currency_check;
ALTER TABLE billing.topups ADD CONSTRAINT topups_currency_check CHECK (currency ~ '^[A-Z]{3}$');

-- Three new accounts, none of them owned:
--   fx_clearing  our open position: what renters paid in one currency for what hosts are owed in another
--   fx_margin    revenue, raised by credits: the margin on those conversions, its own line
--   sales_tax    liability: VAT, GST or sales tax outside India, owed where the renter is
ALTER TABLE billing.ledger_entries DROP CONSTRAINT ledger_entries_account_check;
ALTER TABLE billing.ledger_entries ADD CONSTRAINT ledger_entries_account_check CHECK (account IN (
    'renter_wallet', 'renter_purchased', 'host_payable', 'platform_revenue', 'gateway_clearing', 'promotions',
    'refunds_pending', 'disputes_frozen', 'tax_cgst', 'tax_sgst', 'tax_igst', 'gst_on_unused_credit',
    'free_credit_expired', 'chargeback_losses', 'payouts_in_flight', 'payouts_paid', 'tds_payable', 'host_receivable',
    'earnings_forfeited', 'gateway_fees', 'gst_input_credit', 'write_offs', 'bank', 'fx_clearing', 'fx_margin',
    'sales_tax')) NOT VALID;
ALTER TABLE billing.ledger_entries VALIDATE CONSTRAINT ledger_entries_account_check;

-- One entry an account, owner, lot and currency in a transaction. The release before names the constraint when it posts, so
-- the wider one takes its name.
CREATE UNIQUE INDEX ledger_entries_once_a_currency ON billing.ledger_entries (txn_id, account, owner_id, lot_id, currency)
    NULLS NOT DISTINCT;
ALTER TABLE billing.ledger_entries DROP CONSTRAINT ledger_entries_txn_account_owner_lot_key;
ALTER TABLE billing.ledger_entries ADD CONSTRAINT ledger_entries_txn_account_owner_lot_key
    UNIQUE USING INDEX ledger_entries_once_a_currency;

-- Reference rates, a day's set at a time, from one source (the European Central Bank's to start): how many of each
-- currency's minor units one euro is, exactly. Kept for good, since conversions point at them.
CREATE TABLE billing.fx_rate_sets (
    id         uuid        PRIMARY KEY,
    source     text        NOT NULL CHECK (source <> ''),
    as_of      date        NOT NULL,
    fetched_at timestamptz NOT NULL,
    UNIQUE (source, as_of)
);
CREATE INDEX fx_rate_sets_newest ON billing.fx_rate_sets (as_of DESC, fetched_at DESC);
CREATE TABLE billing.fx_rates (
    set_id        uuid            NOT NULL REFERENCES billing.fx_rate_sets (id),
    currency      text            NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    minor_per_eur numeric(30, 10) NOT NULL CHECK (minor_per_eur > 0),
    PRIMARY KEY (set_id, currency)
);

-- A quote: a day's rates and our margin over them, for renters paying in one currency. A booking locks one, and everything
-- it's charged, refunded or given back converts at it, whatever rates do meanwhile.
CREATE TABLE billing.fx_quotes (
    id                  uuid        PRIMARY KEY,
    set_id              uuid        NOT NULL REFERENCES billing.fx_rate_sets (id),
    currency            text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    margin_basis_points integer     NOT NULL CHECK (margin_basis_points BETWEEN 0 AND 2000),
    created_at          timestamptz NOT NULL,
    UNIQUE (set_id, currency, margin_basis_points)
);

-- A conversion inside one ledger transaction: what fx_clearing was credited in one currency and debited in another, at the
-- quote's rate. The margin isn't in it: that's the transaction's fx_margin entry.
CREATE TABLE billing.fx_conversions (
    txn_id            uuid        NOT NULL,
    quote_id          uuid        NOT NULL REFERENCES billing.fx_quotes (id),
    credited_currency text        NOT NULL CHECK (credited_currency ~ '^[A-Z]{3}$'),
    credited_minor    bigint      NOT NULL CHECK (credited_minor > 0),
    debited_currency  text        NOT NULL CHECK (debited_currency ~ '^[A-Z]{3}$'),
    debited_minor     bigint      NOT NULL CHECK (debited_minor > 0),
    created_at        timestamptz NOT NULL,
    PRIMARY KEY (txn_id, credited_currency, debited_currency),
    CONSTRAINT fx_conversions_two_currencies CHECK (credited_currency <> debited_currency)
);

DO $$
DECLARE
    kept text;
BEGIN
    FOREACH kept IN ARRAY ARRAY['fx_rate_sets', 'fx_rates', 'fx_quotes', 'fx_conversions'] LOOP
        EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON billing.%I FOR EACH ROW EXECUTE FUNCTION '
                       'billing.refuse_change()', kept || '_append_only', kept);
        EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON billing.%I FOR EACH STATEMENT EXECUTE FUNCTION '
                       'billing.refuse_change()', kept || '_no_truncate', kept);
        EXECUTE format('GRANT SELECT, INSERT ON billing.%I TO idleo_application', kept);
    END LOOP;
END
$$;

-- Every transaction balances in each of its currencies, and one with two has its conversion: checked at commit.
CREATE OR REPLACE FUNCTION billing.check_ledger_transaction_balanced() RETURNS trigger
    LANGUAGE plpgsql AS $$
DECLARE
    unbalanced record;
    currencies integer;
BEGIN
    SELECT currency, sum(CASE direction WHEN 'debit' THEN amount_paise ELSE -amount_paise END) AS net
    INTO unbalanced
    FROM billing.ledger_entries
    WHERE txn_id = NEW.txn_id
    GROUP BY currency
    HAVING sum(CASE direction WHEN 'debit' THEN amount_paise ELSE -amount_paise END) <> 0
    LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'ledger transaction % is unbalanced: debits minus credits is % % minor units', NEW.txn_id,
            unbalanced.net, unbalanced.currency
            USING ERRCODE = 'check_violation';
    END IF;
    SELECT count(DISTINCT currency) INTO currencies FROM billing.ledger_entries WHERE txn_id = NEW.txn_id;
    IF currencies > 1 AND NOT EXISTS (SELECT 1 FROM billing.fx_conversions WHERE txn_id = NEW.txn_id) THEN
        RAISE EXCEPTION 'ledger transaction % mixes % currencies without a conversion', NEW.txn_id, currencies
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

-- The ledger's checks (V78), each currency by itself, and two more for conversions.
CREATE OR REPLACE FUNCTION billing.ledger_check_names() RETURNS TABLE (check_number integer, name text)
    LANGUAGE sql IMMUTABLE AS $$
    VALUES (1, 'each transaction balances in every currency'),
           (2, 'all debits equal all credits in every currency'),
           (3, 'no wallet below zero or holding more than it has'),
           (4, 'every wallet equals its ledger entries'),
           (5, 'every wallet''s reserved amount equals its active holds'),
           (6, 'every hold equals its recorded changes'),
           (7, 'no host''s earnings below zero'),
           (8, 'every credit lot equals its entries and none is below zero'),
           (9, 'credit from before lots nets to zero'),
           (10, 'nothing frozen or refunding below zero'),
           (11, 'every paid top-up credited exactly once'),
           (12, 'every processed refund part debited exactly once'),
           (13, 'no payout in flight below zero'),
           (14, 'paid equals the sum of processed payouts'),
           (15, 'a receivable is only recovered, never paid out'),
           (16, 'no session charged past its spending cap'),
           (17, 'every billed minute had both witnesses'),
           (18, 'currencies meet only in a recorded conversion'),
           (19, 'every conversion is at its quoted rate')
$$;

CREATE OR REPLACE FUNCTION billing.ledger_check_findings()
    RETURNS TABLE (check_number integer, subject uuid, actual bigint, expected bigint)
    LANGUAGE sql STABLE AS $$
    select 1, txn_id, sum(case direction when 'debit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries group by txn_id, currency
    having sum(case direction when 'debit' then amount_paise else -amount_paise end) <> 0
    union all
    select 2, null::uuid, debits, credits from (
        select coalesce(sum(amount_paise) filter (where direction = 'debit'), 0) as debits,
               coalesce(sum(amount_paise) filter (where direction = 'credit'), 0) as credits
        from billing.ledger_entries group by currency) totals
    where debits <> credits
    union all
    select 3, user_id, balance_paise, reserved_paise from billing.wallets
    where balance_paise < 0 or reserved_paise < 0 or reserved_paise > balance_paise
    union all
    select 4, coalesce(w.user_id, l.owner_id), coalesce(w.balance_paise, 0), coalesce(l.paise, 0)
    from billing.wallets w
    full join (select owner_id, currency,
                      sum(case direction when 'credit' then amount_paise else -amount_paise end) as paise
               from billing.ledger_entries where account in ('renter_wallet', 'renter_purchased')
               group by owner_id, currency) l on l.owner_id = w.user_id and l.currency = w.currency
    where coalesce(w.balance_paise, 0) <> coalesce(l.paise, 0)
    union all
    select 5, coalesce(w.user_id, h.user_id), coalesce(w.reserved_paise, 0), coalesce(h.paise, 0)
    from billing.wallets w
    full join (select user_id, currency, sum(amount_paise) as paise from billing.reservations where status = 'active'
               group by user_id, currency) h on h.user_id = w.user_id and h.currency = w.currency
    where coalesce(w.reserved_paise, 0) <> coalesce(h.paise, 0)
    union all
    select 6, r.user_id, coalesce(sum(c.after_paise - c.before_paise), 0),
           case when r.status = 'active' then r.amount_paise else 0 end
    from billing.reservations r left join billing.reservation_changes c on c.reservation_id = r.id
    group by r.id, r.user_id, r.status, r.amount_paise
    having coalesce(sum(c.after_paise - c.before_paise), 0)
           <> case when r.status = 'active' then r.amount_paise else 0 end
    union all
    select 7, owner_id, sum(case direction when 'credit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries where account = 'host_payable' group by owner_id, currency
    having sum(case direction when 'credit' then amount_paise else -amount_paise end) < 0
    union all
    select 8, l.user_id, l.remaining_paise,
           coalesce(sum(case e.direction when 'credit' then e.amount_paise else -e.amount_paise end), 0)
    from billing.credit_lots l
    left join billing.ledger_entries e on e.lot_id = l.id and e.currency = l.currency
                                       and e.account in ('renter_wallet', 'renter_purchased')
    group by l.id, l.user_id, l.remaining_paise
    having l.remaining_paise < 0
        or l.remaining_paise <> coalesce(sum(case e.direction when 'credit' then e.amount_paise
                                                              else -e.amount_paise end), 0)
    union all
    select 9, owner_id, sum(case direction when 'credit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries where account in ('renter_wallet', 'renter_purchased') and lot_id is null
    group by owner_id, currency
    having sum(case direction when 'credit' then amount_paise else -amount_paise end) <> 0
    union all
    select 10, owner_id, sum(case direction when 'credit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries where account in ('disputes_frozen', 'refunds_pending') group by owner_id, account, currency
    having sum(case direction when 'credit' then amount_paise else -amount_paise end) < 0
    union all
    select 11, t.id, (select count(*) from billing.ledger_entries e
                      where e.ref_type = 'topup' and e.ref_id = t.id and e.account = 'renter_purchased'
                        and e.direction = 'credit'), 1::bigint
    from billing.topups t
    where t.status = 'paid' and (select count(*) from billing.ledger_entries e
                                 where e.ref_type = 'topup' and e.ref_id = t.id and e.account = 'renter_purchased'
                                   and e.direction = 'credit') <> 1
    union all
    select 12, p.id, (select count(*) from billing.ledger_entries e
                      where e.ref_type = 'credit_refund_processed' and e.ref_id = p.id
                        and e.account = 'refunds_pending' and e.direction = 'debit'), 1::bigint
    from billing.refund_parts p
    where p.status = 'processed' and (select count(*) from billing.ledger_entries e
                                      where e.ref_type = 'credit_refund_processed' and e.ref_id = p.id
                                        and e.account = 'refunds_pending' and e.direction = 'debit') <> 1
    union all
    select 13, owner_id, sum(case direction when 'credit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries where account = 'payouts_in_flight' group by owner_id, currency
    having sum(case direction when 'credit' then amount_paise else -amount_paise end) < 0
    union all
    select 14, coalesce(paid.owner_id, processed.user_id), coalesce(paid.paise, 0), coalesce(processed.paise, 0)
    from (select owner_id, currency,
                 sum(case direction when 'credit' then amount_paise else -amount_paise end) as paise
          from billing.ledger_entries where account = 'payouts_paid' group by owner_id, currency) paid
    full join (select user_id, currency, sum(net_paise) as paise from payouts.payouts where status = 'processed'
               group by user_id, currency) processed
           on processed.user_id = paid.owner_id and processed.currency = paid.currency
    where coalesce(paid.paise, 0) <> coalesce(processed.paise, 0)
    union all
    select 15, txn_id, amount_paise, 0::bigint from billing.ledger_entries
    where account = 'host_receivable' and ref_type in ('payout', 'payout_paid', 'payout_returned', 'payout_reversed')
    union all
    select 15, owner_id, sum(case direction when 'debit' then amount_paise else -amount_paise end), 0::bigint
    from billing.ledger_entries where account = 'host_receivable' group by owner_id, currency
    having sum(case direction when 'debit' then amount_paise else -amount_paise end) < 0
    union all
    select 16, m.session_id,
           (select coalesce(sum(amount_paise), 0) from metering.settlements s where s.session_id = m.session_id)
           - (select coalesce(sum(refunded_paise), 0) from metering.waivers w where w.session_id = m.session_id),
           m.max_spend_paise
    from metering.metered_sessions m
    where (select coalesce(sum(amount_paise), 0) from metering.settlements s where s.session_id = m.session_id)
        - (select coalesce(sum(refunded_paise), 0) from metering.waivers w where w.session_id = m.session_id)
        > m.max_spend_paise
    union all
    select 17, session_id, 1::bigint, 0::bigint from metering.usage_minutes
    where billed and not (agent_reported and lease_alive and agent_attempt = lease_attempt)
    union all
    -- A transaction in more than one currency is a conversion: what each side moved through fx_clearing is what the
    -- conversion recorded.
    select 18, coalesce(e.txn_id, c.txn_id), coalesce(e.net, 0), coalesce(c.net, 0)
    from (select txn_id, currency, sum(case direction when 'credit' then amount_paise else -amount_paise end) as net
          from billing.ledger_entries where account = 'fx_clearing' group by txn_id, currency) e
    full join (select txn_id, currency, sum(net) as net from (
                   select txn_id, credited_currency as currency, credited_minor as net from billing.fx_conversions
                   union all
                   select txn_id, debited_currency, -debited_minor from billing.fx_conversions) legs
               group by txn_id, currency) c on c.txn_id = e.txn_id and c.currency = e.currency
    where coalesce(e.net, 0) <> coalesce(c.net, 0)
    union all
    select 18, txn_id, count(distinct currency), 1::bigint from billing.ledger_entries e
    group by txn_id
    having count(distinct currency) > 1
       and not exists (select 1 from billing.fx_conversions c where c.txn_id = e.txn_id)
    union all
    -- At the rate its quote locked, to the minor unit either side rounds to.
    select 19, c.txn_id, c.credited_minor, round(c.debited_minor * cr.minor_per_eur / dr.minor_per_eur)::bigint
    from billing.fx_conversions c
    join billing.fx_quotes q on q.id = c.quote_id
    join billing.fx_rates cr on cr.set_id = q.set_id and cr.currency = c.credited_currency
    join billing.fx_rates dr on dr.set_id = q.set_id and dr.currency = c.debited_currency
    where abs(c.credited_minor - c.debited_minor * cr.minor_per_eur / dr.minor_per_eur)
          > greatest(1, cr.minor_per_eur / dr.minor_per_eur)
$$;
