package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.sessions.SupportFiles;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The screenshots and logs sent with messages (ADR 0106). Each is checked ({@link AttachmentCheck}) and support keeps its
 * own copy: written under a note that it's to be deleted, which the message claims as it commits, so nothing is left
 * behind by a crash between. A file whose row is deleted, however, is deleted from storage by {@link #sweep}.
 */
@Component
class Attachments {

    private static final Logger log = LoggerFactory.getLogger(Attachments.class);
    private static final Duration UNCLAIMED_FOR = Duration.ofHours(1);
    private static final Duration LINK_FOR = Duration.ofMinutes(5);

    /** One kept file of a message. */
    record Attachment(
            UUID id, UUID ticketId, UUID messageId, String kind, String name, String contentType, long sizeBytes) {}

    /** A checked file written to storage, not yet any message's. */
    record Written(UUID id, String key, AttachmentCheck.Kept file) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final SupportFiles files;
    private final OneAtATime oneAtATime;

    Attachments(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            SupportFiles files,
            OneAtATime oneAtATime) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.files = files;
        this.oneAtATime = oneAtATime;
    }

    /**
     * The person's uploads, checked and written, ready to be claimed by their message. A file that isn't one we take is
     * refused, naming it, before anything is saved.
     */
    List<Written> write(UUID user, UUID ticket, List<UUID> uploads) {
        var checked = new ArrayList<AttachmentCheck.Kept>();
        for (var upload : uploads.stream().distinct().toList()) {
            var sent = files.uploaded(user, upload)
                    .orElseThrow(() -> ApiProblem.invalid("attachments", "That file didn't finish uploading."));
            try {
                checked.add(AttachmentCheck.check(sent.name(), sent.bytes()));
            } catch (AttachmentCheck.Refused refused) {
                throw ApiProblem.invalid("attachments", sent.name() + ": " + refused.getMessage());
            }
        }
        if (checked.stream().filter(file -> file.kind().equals("image")).count() > AttachmentCheck.MOST_PICTURES
                || checked.stream().filter(file -> file.kind().equals("log")).count() > AttachmentCheck.MOST_LOGS) {
            throw ApiProblem.invalid("attachments", "Up to 3 pictures and 1 log.");
        }
        return write(ticket, checked);
    }

    /** Checked files, written. */
    List<Written> write(UUID ticket, List<AttachmentCheck.Kept> checked) {
        var written = new ArrayList<Written>();
        for (var file : checked) {
            var id = ids.newId();
            var key = "support/" + ticket + "/" + id;
            transactions.executeWithoutResult(
                    status -> jdbc.sql("insert into support.dead_objects (object_key, since) values (:key, :now)")
                            .param("key", key)
                            .param("now", Timestamp.from(clock.instant()))
                            .update());
            files.keep(key, file.bytes(), file.contentType());
            written.add(new Written(id, key, file));
        }
        return written;
    }

    /** The message they're of takes them, in its own transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    void claim(UUID ticket, UUID message, List<Written> written) {
        for (var one : written) {
            jdbc.sql("""
                            insert into support.attachments
                                (id, ticket_id, message_id, kind, name, content_type, size_bytes, object_key, created_at)
                            values (:id, :ticket, :message, :kind, :name, :type, :size, :key, :now)
                            """)
                    .param("id", one.id())
                    .param("ticket", ticket)
                    .param("message", message)
                    .param("kind", one.file().kind())
                    .param("name", one.file().name())
                    .param("type", one.file().contentType())
                    .param("size", one.file().bytes().length)
                    .param("key", one.key())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
            jdbc.sql("delete from support.dead_objects where object_key = :key")
                    .param("key", one.key())
                    .update();
        }
    }

    /**
     * The uploads have been copied and their message is saved: they're deleted. Called outside its transaction, and one
     * that can't be deleted now expires as any upload does.
     */
    void discard(UUID user, List<UUID> uploads) {
        for (var upload : uploads) {
            try {
                files.discard(user, upload);
            } catch (RuntimeException later) {
                log.warn("A support upload couldn't be deleted: {}", later.toString());
            }
        }
    }

    List<Attachment> of(UUID ticket) {
        return jdbc.sql("select * from support.attachments where ticket_id = :ticket order by created_at, id")
                .param("ticket", ticket)
                .query((rs, n) -> new Attachment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("ticket_id", UUID.class),
                        rs.getObject("message_id", UUID.class),
                        rs.getString("kind"),
                        rs.getString("name"),
                        rs.getString("content_type"),
                        rs.getLong("size_bytes")))
                .list();
    }

    /** A link that downloads one of the ticket's files for a few minutes; 404 for any other. */
    Link link(UUID ticket, UUID attachment) {
        record Stored(String key, String name) {}
        Optional<Stored> found = jdbc.sql(
                        "select object_key, name from support.attachments where id = :id and ticket_id = :ticket")
                .param("id", attachment)
                .param("ticket", ticket)
                .query((rs, n) -> new Stored(rs.getString("object_key"), rs.getString("name")))
                .optional();
        var stored = found.orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such file."));
        return new Link(
                URI.create(files.download(stored.key(), stored.name(), LINK_FOR).toString()),
                Instant.now(clock).plus(LINK_FOR));
    }

    record Link(URI url, Instant expiresAt) {}

    @Scheduled(fixedDelayString = "${support.email-every}")
    void sweep() {
        oneAtATime.run("support:files", () -> {
            var keys = jdbc.sql("""
                            select object_key from support.dead_objects
                            where since is null or since < :before limit 100
                            """)
                    .param("before", Timestamp.from(clock.instant().minus(UNCLAIMED_FOR)))
                    .query(String.class)
                    .list();
            for (var key : keys) {
                remove(key);
            }
        });
    }

    private void remove(@Nullable String key) {
        if (key == null) {
            return;
        }
        try {
            files.remove(key);
            jdbc.sql("delete from support.dead_objects where object_key = :key")
                    .param("key", key)
                    .update();
        } catch (RuntimeException later) {
            // Tried again on the next run.
            log.warn("A support file couldn't be deleted yet: {}", later.toString());
        }
    }
}
