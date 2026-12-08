-- What Stripe settles to our bank, matched item by item as Razorpay's is (ADR 0055, ADR 0066). A settlement now says whose it is
-- and its currency; the release before writes only Razorpay's, in rupees, which the defaults say.

ALTER TABLE billing.settlements
    ADD COLUMN provider        text   NOT NULL DEFAULT 'razorpay' CHECK (provider IN ('razorpay', 'stripe')),
    ADD COLUMN currency        text   NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    -- What went to hosts from the same balance before the rest reached the bank (Stripe Connect), less what came back.
    ADD COLUMN transfers_minor bigint NOT NULL DEFAULT 0,
    -- The transaction that took it out of the bank again, when the bank sent it back.
    ADD COLUMN returned_txn_id uuid   UNIQUE,
    ADD CONSTRAINT settlements_rupees_are_razorpays CHECK ((provider = 'razorpay') = (currency = 'INR'));
-- contract: Stripe takes money out of the bank when its balance is below zero, and may give a fee back; Razorpay's stay above, safe since 9210efba
ALTER TABLE billing.settlements DROP CONSTRAINT settlements_amount_paise_check;
-- contract: as above, safe since 9210efba
ALTER TABLE billing.settlements DROP CONSTRAINT settlements_fees_paise_check;
ALTER TABLE billing.settlements
    ADD CONSTRAINT settlements_razorpays_above_zero CHECK (provider <> 'razorpay' OR (amount_paise >= 0 AND fees_paise >= 0));

ALTER TABLE billing.settlement_items
    ADD COLUMN provider        text   NOT NULL DEFAULT 'razorpay' CHECK (provider IN ('razorpay', 'stripe')),
    -- The settlement's currency, which every amount but ours is in.
    ADD COLUMN currency        text   NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$'),
    -- What it was before the provider converted it, when it did: ours is in this currency.
    ADD COLUMN source_minor    bigint CHECK (source_minor > 0),
    ADD COLUMN source_currency text   CHECK (source_currency ~ '^[A-Z]{3}$'),
    -- What it matched here: the top-up, refund part, chargeback or payout.
    ADD COLUMN our_id          uuid,
    ADD CONSTRAINT settlement_items_converted CHECK ((source_minor IS NULL) = (source_currency IS NULL)
                                                     AND source_currency IS DISTINCT FROM currency);
CREATE INDEX settlement_items_ours ON billing.settlement_items (our_id) WHERE our_id IS NOT NULL;
-- contract: a fee of the provider's own is an item too, and a fee may be given back; the release before writes neither, safe since 9210efba
ALTER TABLE billing.settlement_items DROP CONSTRAINT settlement_items_type_check;
ALTER TABLE billing.settlement_items
    ADD CONSTRAINT settlement_items_type_check CHECK (type IN ('payment', 'refund', 'adjustment', 'transfer', 'fee'));
-- contract: as above, safe since 9210efba
ALTER TABLE billing.settlement_items DROP CONSTRAINT settlement_items_fee_paise_check;

-- A conversion the provider made as it settled, at its own rate, beside ours at a quote's.
-- contract: the release before always writes a quote, safe since 9210efba
ALTER TABLE billing.fx_conversions ALTER COLUMN quote_id DROP NOT NULL;
ALTER TABLE billing.fx_conversions
    ADD COLUMN settlement_id text REFERENCES billing.settlements (id),
    ADD CONSTRAINT fx_conversions_by_one CHECK ((quote_id IS NULL) <> (settlement_id IS NULL));

-- The ledger's checks (V104), and two for settlements.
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
           (19, 'every conversion is at its quoted rate'),
           (20, 'every settlement is booked as it was settled'),
           (21, 'every conversion a provider made is in its settlement')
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
    union all
    -- What a settlement put in the bank, and paid hosts on the way, is what its transaction books to it.
    select 20, s.txn_id,
           coalesce(sum(case e.direction when 'debit' then e.amount_paise else -e.amount_paise end), 0)::bigint,
           s.amount_paise + s.transfers_minor
    from billing.settlements s
    left join billing.ledger_entries e on e.txn_id = s.txn_id and e.account = 'bank' and e.currency = s.currency
    where s.txn_id is not null
    group by s.id, s.txn_id, s.amount_paise, s.transfers_minor
    having coalesce(sum(case e.direction when 'debit' then e.amount_paise else -e.amount_paise end), 0)
           <> s.amount_paise + s.transfers_minor
    union all
    -- What it turned into its own currency is what its converted items came to.
    select 21, c.txn_id, c.net::bigint, coalesce(i.net, 0)::bigint
    from (select f.txn_id, f.settlement_id,
                 sum(case when f.credited_currency = s.currency then f.credited_minor else -f.debited_minor end) as net
          from billing.fx_conversions f join billing.settlements s on s.id = f.settlement_id
          group by f.txn_id, f.settlement_id) c
    left join (select settlement_id, sum(credit_paise - debit_paise) as net from billing.settlement_items
               where source_currency is not null group by settlement_id) i on i.settlement_id = c.settlement_id
    where c.net <> coalesce(i.net, 0)
$$;
