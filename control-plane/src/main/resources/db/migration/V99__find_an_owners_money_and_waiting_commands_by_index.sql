-- What the load test found at a launch year's size (ADR 0065, docs/reference/capacity.md).

-- An owner's side of the ledger, newest first: a host's earnings, history and last payout, and a renter's refunds and
-- disputes. Each was a read of every entry of its account: 10 seconds at 10 million entries. What's summed is in the index, so
-- a year's earnings don't read the table. A renter's own credit has ledger_entries_renter_history.
CREATE INDEX ledger_entries_by_owner ON billing.ledger_entries (owner_id, account, created_at DESC, id DESC)
    INCLUDE (ref_type, direction, amount_paise)
    WHERE account IN ('host_payable', 'refunds_pending', 'disputes_frozen', 'payouts_in_flight', 'payouts_paid',
        'host_receivable');

-- The commands a sweep may have to send, and those it marks expired: few, however many were ever sent.
CREATE INDEX agent_commands_due ON agentgateway.agent_commands (host_id)
    WHERE status = 'pending' OR (status = 'sent' AND requires_ack);
CREATE INDEX agent_commands_to_expire ON agentgateway.agent_commands (expires_at) WHERE status = 'pending';
