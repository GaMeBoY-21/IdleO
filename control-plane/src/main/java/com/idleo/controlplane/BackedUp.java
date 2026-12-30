package com.idleo.controlplane;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Whether a row is in the database's backups yet (ADR 0047: every WAL segment is archived as it fills, at least every 30
 * seconds). Money leaves only for a decision that is (payouts, refunds): a server lost before a payout's row was archived
 * would be restored without it, and the next run would pay the host again, under a new idempotency key.
 */
@Component
public class BackedUp {

    private final JdbcClient jdbc;

    BackedUp(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Whether what was written at {@code lsn}, a place in the write-ahead log, has been archived: true once a later segment
     * than its own has been. While archiving fails, nothing new is (the alert DatabaseArchivingFailing). True where nothing
     * is archived at all (the tests' and the end-to-end databases), and for a row with no place, made before it was kept.
     */
    public boolean holds(@Nullable String lsn) {
        if (lsn == null) {
            return true;
        }
        return jdbc.sql("""
                        select current_setting('archive_mode') = 'off'
                            or coalesce((select left(last_archived_wal, 24) > pg_walfile_name(cast(:lsn as pg_lsn))
                                         from pg_stat_archiver), false)
                        """).param("lsn", lsn).query(Boolean.class).single();
    }
}
