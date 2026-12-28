package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.ControlPlaneTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Each grant is limited by storage itself, not by agents behaving (ADR 0016): real S3 calls against MinIO. */
@ControlPlaneTest
class StorageGrantScopeTests {

    @Autowired
    StorageGrants grants;

    @Autowired
    StorageProperties properties;

    private static void put(S3Client s3, String key) {
        TestS3.put(s3, key, "data");
    }

    private static String get(S3Client s3, String key) {
        return TestS3.get(s3, key);
    }

    private static void refused(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        S3Exception.class, e -> assertThat(e.statusCode()).isEqualTo(403));
    }

    @Test
    void theAttemptGrantWritesOnlyItsOwnAttempt() {
        var session = UUID.randomUUID();
        var upload = "uploads/" + UUID.randomUUID() + "/";
        var minted = grants.mint(session, 2, null, java.util.List.of());
        try (var attempt = TestS3.as(minted.attemptGrant())) {
            put(attempt, StorageLayout.attemptPrefix(session, 2) + "checkpoints/00000001/state.json");

            refused(() -> put(attempt, upload + "data.txt"));
            refused(() -> put(attempt, StorageLayout.attemptPrefix(session, 1) + "outputs/result.json"));
            refused(() -> put(attempt, StorageLayout.attemptPrefix(UUID.randomUUID(), 2) + "x"));
        }
        assertThat(minted.readGrant())
                .as("no input and no resume: no read grant")
                .isNull();
    }

    @Test
    void theReadGrantReadsTheInputAndTheResumeCheckpointAndWritesNothing() {
        var session = UUID.randomUUID();
        var upload = "uploads/" + UUID.randomUUID() + "/";
        var otherUpload = "uploads/" + UUID.randomUUID() + "/";
        try (var root = TestS3.root(properties)) {
            put(root, upload + "data.txt");
            put(root, otherUpload + "data.txt");
            put(root, StorageLayout.checkpointFolder(session, 1, 3) + "state.json");
            put(root, StorageLayout.checkpointFolder(session, 1, 2) + "state.json");
        }
        var minted = grants.mint(session, 2, new StorageGrants.ResumeFrom(1, 3), java.util.List.of(upload));

        try (var read = TestS3.as(minted.readGrant())) {
            assertThat(get(read, upload + "data.txt")).isEqualTo("data");
            assertThat(get(read, StorageLayout.checkpointFolder(session, 1, 3) + "state.json"))
                    .isEqualTo("data");

            refused(() -> get(read, StorageLayout.checkpointFolder(session, 1, 2) + "state.json"));
            refused(() -> get(read, otherUpload + "data.txt"));
            refused(() -> put(read, upload + "data.txt"));
            refused(() -> put(read, StorageLayout.attemptPrefix(session, 2) + "outputs/x"));
        }
        try (var attempt = TestS3.as(minted.attemptGrant())) {
            refused(() -> get(attempt, upload + "data.txt"));
        }
    }

    /** Grants last 15 minutes (ADR 0090), so a long upload is started with one key and finished with the next. */
    @Test
    void anUploadStartedWithOneGrantIsFinishedWithTheNext() {
        var session = UUID.randomUUID();
        var key = StorageLayout.attemptPrefix(session, 1) + "outputs/model.bin";
        var bucket = properties.bucket();
        // Storage's smallest part, and a last one that may be smaller.
        var first = new byte[5 * 1024 * 1024];
        var last = new byte[] {1, 2, 3};
        String upload;
        String firstTag;
        var minted = grants.mint(session, 1, null, java.util.List.of()).attemptGrant();
        try (var s3 = TestS3.as(minted)) {
            upload = s3.createMultipartUpload(request -> request.bucket(bucket).key(key))
                    .uploadId();
            var id = upload;
            firstTag = s3.uploadPart(
                            request ->
                                    request.bucket(bucket).key(key).uploadId(id).partNumber(1),
                            RequestBody.fromBytes(first))
                    .eTag();
        }

        var refreshed = grants.mint(session, 1, null, java.util.List.of()).attemptGrant();
        assertThat(refreshed.accessKeyId()).isNotEqualTo(minted.accessKeyId());
        try (var s3 = TestS3.as(refreshed)) {
            var lastTag = s3.uploadPart(
                            request -> request.bucket(bucket)
                                    .key(key)
                                    .uploadId(upload)
                                    .partNumber(2),
                            RequestBody.fromBytes(last))
                    .eTag();
            s3.completeMultipartUpload(request -> request.bucket(bucket)
                    .key(key)
                    .uploadId(upload)
                    .multipartUpload(parts -> parts.parts(
                            CompletedPart.builder().partNumber(1).eTag(firstTag).build(),
                            CompletedPart.builder().partNumber(2).eTag(lastTag).build())));
            assertThat(s3.headObject(request -> request.bucket(bucket).key(key)).contentLength())
                    .isEqualTo(first.length + last.length);
        }
    }

    @Test
    void aGrantNeverPrintsItsSecrets() {
        var grant = grants.mint(UUID.randomUUID(), 1, null, java.util.List.of()).attemptGrant();
        assertThat(grant.toString()).doesNotContain(grant.secretAccessKey(), grant.sessionToken());
    }
}
