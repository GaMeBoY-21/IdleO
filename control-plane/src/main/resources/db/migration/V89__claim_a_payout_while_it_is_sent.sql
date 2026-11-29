-- A payout is claimed by the one instance sending it to RazorpayX, until its answer is in or the claim runs out (ADR
-- 0040): two sends at once would ask twice, and a second ask refused would mark a payout failed that the first one paid.
ALTER TABLE payouts.payouts ADD COLUMN sending_until timestamptz;
