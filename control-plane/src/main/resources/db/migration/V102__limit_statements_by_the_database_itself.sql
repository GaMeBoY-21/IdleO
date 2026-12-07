-- The limits every connection asked for itself (ADR 0062): no statement past a minute, no transaction idle past a minute. The
-- pooler (ADR 0065) doesn't pass a client's options on, so they're the database's defaults now; what needs longer still asks
-- (the migration Job does).
DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET statement_timeout = %L', current_database(), '60s');
    EXECUTE format('ALTER DATABASE %I SET idle_in_transaction_session_timeout = %L', current_database(), '60s');
END
$$;
