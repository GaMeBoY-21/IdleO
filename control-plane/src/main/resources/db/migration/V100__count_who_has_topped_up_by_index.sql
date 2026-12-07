-- How many people have ever topped up, for the control room every 10 minutes: every payment was read for it (ADR 0065).
CREATE INDEX topups_paid_by_user ON billing.topups (user_id) WHERE status = 'paid';
