-- Messages are sealed at rest (ADR 0079), and the plain column goes in a later release. That release must not run while a
-- single message is still in plain words: it would lose them. So the backfill (MessageSealing) reports here how many it
-- left after each run, and the release that drops the column calls messaging.refuse_unless_every_message_is_sealed()
-- before it does, which stops the migration, and with it the release, unless that report says none and none are left now
-- (scripts/checks/migrations.sh refuses the drop without the call).
-- lock: messaging.messages is empty in production, where the messages switch has been off since the table came (V124)

create table messaging.sealing_progress (
    only_row boolean primary key default true check (only_row),
    plain_messages bigint not null check (plain_messages >= 0),
    counted_at timestamptz not null
);

-- The backfill finds what's left by this, and the count stays cheap once nothing is.
create index messages_in_plain_words on messaging.messages (id) where body is not null and body <> '';

create function messaging.refuse_unless_every_message_is_sealed() returns void
language plpgsql as $$
declare
    plain bigint;
    reported bigint;
begin
    select count(*) into plain from messaging.messages where body is not null and body <> '';
    if plain > 0 then
        raise exception 'messaging.messages still holds % messages in plain words: let the backfill (MessageSealing) seal them, and release this once it reports none (ADR 0079)', plain;
    end if;
    if exists (select 1 from messaging.messages) then
        select plain_messages into reported from messaging.sealing_progress;
        if reported is distinct from 0 then
            raise exception 'the backfill (MessageSealing) has not reported every message sealed on this database (it reported %): release this once it has (ADR 0079)', coalesce(reported::text, 'nothing');
        end if;
    end if;
end
$$;
