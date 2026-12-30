package com.idleo.controlplane.sessions.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The pieces storage has of each upload kept in pieces (ADR 0104), {@code sessions.upload_pieces}. */
@Component
class UploadPieceStore {

    /** The one way a piece is stored so far: as the original bytes. */
    static final String PLAIN = "plain";

    /**
     * One piece that is in storage.
     *
     * @param number from 1: it holds the file's bytes from (number - 1) pieces in
     * @param originalBytes how many of the file's bytes it holds
     * @param storedBytes how long its object is
     * @param sha256 of the original bytes, as the client said; the laptop checks it
     * @param encoding how the object holds them
     */
    record Piece(
            UUID uploadId,
            String storedPath,
            int number,
            long originalBytes,
            long storedBytes,
            byte[] sha256,
            String encoding,
            Instant arrivedAt) {}

    /** What arrived of some uploads over a span: how many stored bytes, and when the last did. */
    record Arrived(long bytes, @Nullable Instant last) {}

    /** One piece's arrival: how many stored bytes, and when. */
    record Arrival(long bytes, Instant at) {}

    private final JdbcClient jdbc;

    UploadPieceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records a piece; false if it was already recorded. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean insert(Piece piece) {
        return jdbc.sql("""
                                insert into sessions.upload_pieces
                                    (upload_id, stored_path, number, original_bytes, stored_bytes, sha256, encoding,
                                     arrived_at)
                                values (:uploadId, :path, :number, :original, :stored, :sha256, :encoding, :at)
                                on conflict (upload_id, stored_path, number) do nothing
                                """)
                        .param("uploadId", piece.uploadId())
                        .param("path", piece.storedPath())
                        .param("number", piece.number())
                        .param("original", piece.originalBytes())
                        .param("stored", piece.storedBytes())
                        .param("sha256", piece.sha256())
                        .param("encoding", piece.encoding())
                        .param("at", Timestamp.from(piece.arrivedAt()))
                        .update()
                == 1;
    }

    /** The upload's pieces, by file and number. */
    List<Piece> of(UUID uploadId) {
        return jdbc.sql("select * from sessions.upload_pieces where upload_id = :id order by stored_path, number")
                .param("id", uploadId)
                .query(UploadPieceStore::piece)
                .list();
    }

    /** How many of the upload's original bytes storage has. */
    long arrivedBytes(UUID uploadId) {
        return jdbc.sql("select coalesce(sum(original_bytes), 0) from sessions.upload_pieces where upload_id = :id")
                .param("id", uploadId)
                .query(Long.class)
                .single();
    }

    /** What arrived of these uploads after {@code since} and no later than {@code until}. */
    Arrived between(Collection<UUID> uploadIds, Instant since, Instant until) {
        return jdbc.sql("""
                        select coalesce(sum(stored_bytes), 0) as bytes, max(arrived_at) as last
                        from sessions.upload_pieces
                        where upload_id in (:ids) and arrived_at > :since and arrived_at <= :until
                        """)
                .param("ids", uploadIds)
                .param("since", Timestamp.from(since))
                .param("until", Timestamp.from(until))
                .query((rs, row) -> {
                    var last = rs.getTimestamp("last");
                    return new Arrived(rs.getLong("bytes"), last == null ? null : last.toInstant());
                })
                .single();
    }

    /** The newest {@code most} arrivals of these uploads, the oldest of them first. */
    List<Arrival> newest(Collection<UUID> uploadIds, int most) {
        return jdbc.sql("""
                        select stored_bytes, arrived_at from sessions.upload_pieces
                        where upload_id in (:ids)
                        order by arrived_at desc
                        limit :most
                        """)
                .param("ids", uploadIds)
                .param("most", most)
                .query((rs, row) -> new Arrival(
                        rs.getLong("stored_bytes"),
                        rs.getTimestamp("arrived_at").toInstant()))
                .list()
                .reversed();
    }

    private static Piece piece(ResultSet rs, int row) throws SQLException {
        return new Piece(
                rs.getObject("upload_id", UUID.class),
                rs.getString("stored_path"),
                rs.getInt("number"),
                rs.getLong("original_bytes"),
                rs.getLong("stored_bytes"),
                rs.getBytes("sha256"),
                rs.getString("encoding"),
                rs.getTimestamp("arrived_at").toInstant());
    }
}
