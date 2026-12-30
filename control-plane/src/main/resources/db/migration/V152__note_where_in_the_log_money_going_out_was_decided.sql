-- Money leaves only for a decision that is in the database's backups (BackedUp): a server lost before a payout's or a
-- refund part's row was archived would be restored without it, and it would be paid again. Where in the write-ahead log each
-- was made, filled by the default so the release before this one records it too; a row from before has none. Added and then
-- given its default, so neither table is rewritten.
alter table payouts.payouts add column made_at_lsn pg_lsn;
alter table payouts.payouts alter column made_at_lsn set default pg_current_wal_insert_lsn();
alter table billing.refund_parts add column made_at_lsn pg_lsn;
alter table billing.refund_parts alter column made_at_lsn set default pg_current_wal_insert_lsn();
