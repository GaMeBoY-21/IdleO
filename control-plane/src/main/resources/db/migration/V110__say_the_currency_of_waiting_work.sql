-- What's at stake in a piece of waiting work, in its own currency (ADR 0066).
ALTER TABLE queues.items ADD COLUMN currency text NOT NULL DEFAULT 'INR' CHECK (currency ~ '^[A-Z]{3}$');
