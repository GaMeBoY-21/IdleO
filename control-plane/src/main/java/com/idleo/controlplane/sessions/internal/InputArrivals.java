package com.idleo.controlplane.sessions.internal;

import com.google.protobuf.ByteString;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.agentgateway.AgentCommands;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import gpu.agent.v1.Session.FilePieces;
import gpu.agent.v1.Session.InputPiece;
import gpu.agent.v1.Session.InputPieces;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells a laptop preparing a session which pieces of its inputs are in storage (ADR 0104): in its StartSession as that's
 * delivered, then in InputPieces as more land, and all of them again after its app reconnects. The laptop fetches what it
 * doesn't have, so saying a piece twice changes nothing.
 */
@Component
class InputArrivals {

    static final String COMMAND_TYPE = "input-pieces";

    /** The most pieces one InputPieces names, so no message grows with the upload. */
    private static final int PER_MESSAGE = 500;

    private final JdbcClient jdbc;
    private final AgentCommands commands;
    private final UploadPieceStore pieces;
    private final UploadProperties properties;
    private final IdGenerator ids;
    private final Clock clock;

    InputArrivals(
            JdbcClient jdbc,
            AgentCommands commands,
            UploadPieceStore pieces,
            UploadProperties properties,
            IdGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.commands = commands;
        this.pieces = pieces;
        this.properties = properties;
        this.ids = ids;
        this.clock = clock;
    }

    /** A laptop preparing a session, and the input one of its uploads is. */
    private record Preparing(UUID sessionId, UUID hostId, int attempt, String slot, UUID uploadId) {}

    /** Some pieces of an upload have just landed: every laptop preparing a session on it is told. */
    @Transactional(propagation = Propagation.MANDATORY)
    void landed(UUID uploadId, List<UploadPieceStore.Piece> fresh) {
        if (fresh.isEmpty()) {
            return;
        }
        for (var preparing : preparing("i.upload_id = :id", uploadId)) {
            send(preparing, fresh);
        }
    }

    /** The host's app has reconnected: every piece there is, for each session it's preparing. */
    @Transactional(propagation = Propagation.MANDATORY)
    void again(UUID hostId) {
        for (var preparing : preparing("s.host_id = :id", hostId)) {
            send(preparing, pieces.of(preparing.uploadId()));
        }
    }

    /**
     * The pieces in storage of a session's inputs, for its StartSession as that's delivered. The uploads are locked
     * against a recording under way, so each piece is either read here or sent after.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    List<FilePieces> present(UUID sessionId) {
        record Input(String slot, UUID uploadId) {}
        return jdbc
                .sql("""
                        select i.name, u.id from sessions.session_inputs i
                        join sessions.uploads u on u.id = i.upload_id
                        where i.session_id = :id and u.piece_bytes is not null
                        order by i.name
                        for share of u
                        """)
                .param("id", sessionId)
                .query((rs, row) -> new Input(rs.getString("name"), rs.getObject("id", UUID.class)))
                .list()
                .stream()
                .flatMap(input -> files(input.slot(), pieces.of(input.uploadId())).stream())
                .toList();
    }

    private List<Preparing> preparing(String where, UUID id) {
        return jdbc.sql("""
                        select s.id, s.host_id, s.attempt, i.name, i.upload_id
                        from sessions.sessions s
                        join sessions.session_inputs i on i.session_id = s.id
                        join sessions.uploads u on u.id = i.upload_id
                        where u.piece_bytes is not null and s.state = 'PROVISIONING' and s.host_id is not null
                          and\s""" + where)
                .param("id", id)
                .query((rs, row) -> new Preparing(
                        rs.getObject("id", UUID.class),
                        rs.getObject("host_id", UUID.class),
                        rs.getInt("attempt"),
                        rs.getString("name"),
                        rs.getObject("upload_id", UUID.class)))
                .list();
    }

    private void send(Preparing preparing, List<UploadPieceStore.Piece> landed) {
        var expiresAt = Instant.now(clock).plus(properties.preparingAtMost());
        for (int from = 0; from < landed.size(); from += PER_MESSAGE) {
            var batch = landed.subList(from, Math.min(landed.size(), from + PER_MESSAGE));
            var message = InputPieces.newBuilder()
                    .setSessionId(preparing.sessionId().toString())
                    .setAttempt(preparing.attempt())
                    .setCommandId(ids.newId().toString())
                    .addAllFiles(files(preparing.slot(), batch));
            commands.enqueue(
                    preparing.hostId(),
                    preparing.sessionId(),
                    COMMAND_TYPE,
                    OpenStreamResponse.newBuilder().setInputPieces(message),
                    expiresAt,
                    true);
        }
    }

    /** The pieces by the file they're of, as the laptop reads them. */
    private static List<FilePieces> files(String slot, List<UploadPieceStore.Piece> pieces) {
        Map<String, List<InputPiece>> byFile = new LinkedHashMap<>();
        for (var piece : pieces) {
            byFile.computeIfAbsent(piece.storedPath(), path -> new ArrayList<>())
                    .add(InputPiece.newBuilder()
                            .setNumber(piece.number())
                            .setKey(StorageLayout.uploadPiece(piece.uploadId(), piece.storedPath(), piece.number()))
                            .setStoredBytes(piece.storedBytes())
                            .setSha256(ByteString.copyFrom(piece.sha256()))
                            .setEncoding(piece.encoding())
                            .build());
        }
        return byFile.entrySet().stream()
                .map(file -> FilePieces.newBuilder()
                        .setSlot(slot)
                        .setName(file.getKey())
                        .addAllPieces(file.getValue())
                        .build())
                .toList();
    }
}
