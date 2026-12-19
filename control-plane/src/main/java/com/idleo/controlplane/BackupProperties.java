package com.idleo.controlplane;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Who keeps the database's backups, and where, for {@link BackupWatch} (ADR 0036, 0047, docs/runbooks/backups.md).
 *
 * @param heldBy {@code wal-g}, ./start.sh's stack: the control plane watches the bucket and prefix WAL-G writes to
 *     ({@code WALG_S3_PREFIX} is {@code s3://<bucket>/<prefix>}), read with a key that may only list it, and with no
 *     endpoint watches nothing (tests and the end-to-end stack); or {@code cloudnative-pg}, the cluster's: CloudNativePG
 *     and its Barman Cloud plugin keep them, in a layout of their own, and their own status is watched
 *     (ops/alerts/database.yaml), so the control plane watches nothing. The prod profile sets {@code cloudnative-pg}
 *     and refuses to start with anything else (ProductionSettingsGuard).
 * @param createBucket make the bucket if it's missing: development's MinIO only
 */
@ConfigurationProperties("backups")
public record BackupProperties(
        @DefaultValue("wal-g") String heldBy,
        @DefaultValue Storage storage,
        @DefaultValue("1m") Duration checkEvery,
        boolean createBucket) {

    /** ./start.sh's PostgreSQL, backed up by WAL-G to a bucket the control plane watches. */
    public static final String WAL_G = "wal-g";

    /** The cluster's database, whose backups CloudNativePG keeps and reports on itself. */
    public static final String CLOUDNATIVE_PG = "cloudnative-pg";

    public record Storage(
            @DefaultValue("") String endpoint,
            @DefaultValue("") String bucket,
            @DefaultValue("") String prefix,
            @DefaultValue("auto") String region,
            @DefaultValue("") String accessKeyId,
            @DefaultValue("") String secretAccessKey) {}
}
