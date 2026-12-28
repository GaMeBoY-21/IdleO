package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.hosts.HostGpus;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Complete checkpoints (proto/README.md "Resume", ADR 0016, ADR 0017, ADR 0095). A checkpoint counts only once its
 * {@code _COMPLETE} marker is in storage, never on the agent's word, and it counts from when storage finished writing
 * that marker, on storage's clock: that's what a resume starts from, and where a lost host's minutes stop being charged.
 * One counts no longer once a file its marker lists isn't there at the size it says, or it has been set aside: the one
 * before it is used instead.
 */
@Component
class Checkpoints {

    private static final Logger log = LoggerFactory.getLogger(Checkpoints.class);

    /** What the job's helper writes beside a checkpoint (ADR 0095): the job's word, never trusted further than shown. */
    static final String ABOUT = "idleo-checkpoint.json";

    private static final int ABOUT_AT_MOST = 16 * 1024;
    private static final int MANIFEST_AT_MOST = 4 * 1024 * 1024;
    private static final Pattern SEQ = Pattern.compile("(\\d{8})/(.+)");
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z.+_-]{1,40}");
    private static final Pattern FRAMEWORK = Pattern.compile("[a-z][a-z0-9_-]{0,30}");

    /** A complete checkpoint, and when its marker was written. */
    record Complete(int seq, Instant completedAt) {}

    /** What it takes to carry on from the checkpoints a session has: the most its job said it used. */
    record Held(long sizeBytes, int memoryUsedMb, @Nullable String cudaVersion) {
        static final Held NOTHING = new Held(0, 0, null);
    }

    private record About(
            @Nullable Integer contract,
            @Nullable Long step,
            @Nullable Integer memoryUsedMb,
            @Nullable String cudaVersion,
            Map<String, String> frameworks) {
        static final About NOTHING = new About(null, null, null, null, Map.of());
    }

    private final SessionStorage storage;
    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final SessionStore store;
    private final SessionHints hints;
    private final HostGpus gpus;
    private final JsonMapper json;

    Checkpoints(
            SessionStorage storage,
            JdbcClient jdbc,
            IdGenerator ids,
            SessionStore store,
            SessionHints hints,
            HostGpus gpus,
            JsonMapper json) {
        this.storage = storage;
        this.jdbc = jdbc;
        this.ids = ids;
        this.store = store;
        this.hints = hints;
        this.gpus = gpus;
        this.json = json;
    }

    /**
     * The attempt's newest checkpoint that can be carried on from, out of a listing of storage rather than what the
     * agent reported, so one finished just before its host died still counts. It's recorded if it wasn't yet.
     */
    Optional<Complete> newest(UUID sessionId, int attempt) {
        var prefix = StorageLayout.checkpointsPrefix(sessionId, attempt);
        var aside = setAside(sessionId, attempt);
        var folders = folders(prefix);
        for (var folder : folders.descendingMap().entrySet()) {
            int seq = folder.getKey();
            var files = folder.getValue();
            var marker = files.get(StorageLayout.COMPLETE);
            if (marker == null || aside.contains(seq)) {
                continue;
            }
            var folderKey = StorageLayout.checkpointFolder(sessionId, attempt, seq);
            var why = damage(folderKey, files);
            if (why.isPresent()) {
                log.warn("Session {} attempt {} checkpoint {} is damaged: {}", sessionId, attempt, seq, why.get());
                continue;
            }
            var complete = new Complete(seq, marker.lastModified());
            insert(sessionId, attempt, complete, files);
            return Optional.of(complete);
        }
        return Optional.empty();
    }

    /** Records checkpoint {@code seq} if its marker is in storage and nothing as new is recorded yet. */
    void record(UUID sessionId, int attempt, int seq) {
        var known = jdbc.sql("""
                        select exists (select 1 from sessions.checkpoints
                                       where session_id = :id and attempt = :attempt and step >= :seq)
                        """)
                .param("id", sessionId)
                .param("attempt", attempt)
                .param("seq", seq)
                .query(Boolean.class)
                .single();
        if (known) {
            return;
        }
        var files = folders(StorageLayout.checkpointsPrefix(sessionId, attempt)).getOrDefault(seq, Map.of());
        var marker = files.get(StorageLayout.COMPLETE);
        if (marker == null) {
            log.warn(
                    "Session {} attempt {} reported checkpoint {}, but its completion marker isn't in storage; not "
                            + "recorded",
                    sessionId,
                    attempt,
                    seq);
            return;
        }
        insert(sessionId, attempt, new Complete(seq, marker.lastModified()), files);
    }

    /** Never carries on from this one again (ADR 0095). */
    void setAside(UUID sessionId, int attempt, int seq, String reason) {
        jdbc.sql("""
                        update sessions.checkpoints set set_aside_at = :now, set_aside_reason = :reason
                        where session_id = :id and attempt = :attempt and step = :seq and set_aside_at is null
                        """)
                .param("now", Timestamp.from(store.now()))
                .param("reason", reason)
                .param("id", sessionId)
                .param("attempt", attempt)
                .param("seq", seq)
                .update();
        hints.changed(sessionId);
    }

    /** Whether the session has a checkpoint to carry on from, from any attempt up to {@code attempt}. */
    boolean any(UUID sessionId, int attempt) {
        for (int earlier = attempt; earlier >= 1; earlier--) {
            if (newest(sessionId, earlier).isPresent()) {
                return true;
            }
        }
        return false;
    }

    /** What carrying on takes, from what's recorded. */
    Held held(UUID sessionId) {
        return jdbc.sql("""
                        select coalesce((select size_bytes from sessions.checkpoints
                                         where session_id = :id and set_aside_at is null
                                         order by attempt desc, step desc limit 1), 0) as size_bytes,
                               coalesce(max(memory_used_mb), 0) as memory_used_mb,
                               (select cuda_version from sessions.checkpoints
                                where session_id = :id and cuda_version is not null
                                order by attempt desc, step desc limit 1) as cuda_version
                        from sessions.checkpoints where session_id = :id
                        """)
                .param("id", sessionId)
                .query((rs, n) ->
                        new Held(rs.getLong("size_bytes"), rs.getInt("memory_used_mb"), rs.getString("cuda_version")))
                .single();
    }

    private java.util.Set<Integer> setAside(UUID sessionId, int attempt) {
        return java.util.Set.copyOf(jdbc.sql("""
                        select step from sessions.checkpoints
                        where session_id = :id and attempt = :attempt and set_aside_at is not null
                        """)
                .param("id", sessionId)
                .param("attempt", attempt)
                .query(Integer.class)
                .list());
    }

    /** What storage lists under an attempt's checkpoints, by checkpoint and then each file's path inside it. */
    private TreeMap<Integer, Map<String, SessionStorage.StoredObject>> folders(String prefix) {
        var folders = new TreeMap<Integer, Map<String, SessionStorage.StoredObject>>();
        for (var object : storage.list(prefix)) {
            var key = SEQ.matcher(object.key().substring(prefix.length()));
            if (key.matches() && Integer.parseInt(key.group(1)) >= 1) {
                folders.computeIfAbsent(Integer.parseInt(key.group(1)), seq -> new HashMap<>())
                        .put(key.group(2), object);
            }
        }
        return folders;
    }

    /**
     * Why the checkpoint can't be whole: a file its marker lists that storage hasn't, or has at another size. The
     * bytes themselves are checked by their SHA-256 on the laptop that downloads them.
     */
    private Optional<String> damage(String folderKey, Map<String, SessionStorage.StoredObject> files) {
        var marker = storage.read(folderKey + StorageLayout.COMPLETE, MANIFEST_AT_MOST);
        if (marker.isEmpty()) {
            return Optional.of("its marker can't be read");
        }
        try {
            var listed = json.readTree(marker.get()).path("files");
            var missing = new ArrayList<String>();
            for (JsonNode file : listed) {
                var stored = files.get(file.path("path").asString(""));
                if (stored == null || stored.size() != file.path("size").asLong(-1)) {
                    missing.add(file.path("path").asString(""));
                }
            }
            return missing.isEmpty()
                    ? Optional.empty()
                    : Optional.of(missing.size() + " of its files are missing or the wrong size");
        } catch (JacksonException e) {
            return Optional.of("its marker isn't a manifest");
        }
    }

    private void insert(
            UUID sessionId, int attempt, Complete complete, Map<String, SessionStorage.StoredObject> files) {
        var exists = jdbc.sql("""
                        select exists (select 1 from sessions.checkpoints
                                       where session_id = :id and attempt = :attempt and step = :seq)
                        """)
                .param("id", sessionId)
                .param("attempt", attempt)
                .param("seq", complete.seq())
                .query(Boolean.class)
                .single();
        if (exists) {
            return;
        }
        var folderKey = StorageLayout.checkpointFolder(sessionId, attempt, complete.seq());
        var about = files.containsKey(ABOUT) ? about(folderKey + ABOUT) : About.NOTHING;
        var ran = jdbc.sql("""
                        select host_id, gpu_uuids[1] as gpu_uuid, image from sessions.attempts
                        where session_id = :id and attempt = :attempt
                        """)
                .param("id", sessionId)
                .param("attempt", attempt)
                .query((rs, n) ->
                        new Ran(rs.getObject("host_id", UUID.class), rs.getString("gpu_uuid"), rs.getString("image")))
                .optional();
        var gpu = ran.flatMap(on -> gpus.gpu(on.hostId(), on.gpuUuid()));
        long size = files.entrySet().stream()
                .filter(file -> !file.getKey().equals(StorageLayout.COMPLETE))
                .map(Map.Entry::getValue)
                .sorted(Comparator.comparing(SessionStorage.StoredObject::key))
                .mapToLong(SessionStorage.StoredObject::size)
                .sum();
        int inserted = jdbc.sql("""
                        insert into sessions.checkpoints
                            (id, session_id, attempt, object_key, step, completed_at, created_at, size_bytes, gpu_model,
                             gpu_vram_mb, driver_version, image, contract, job_step, memory_used_mb, cuda_version,
                             frameworks)
                        values (:rowId, :sessionId, :attempt, :key, :step, :completedAt, :now, :size, :model, :vram,
                                :driver, :image, :contract, :jobStep, :memory, :cuda, :frameworks)
                        on conflict (session_id, attempt, step) do nothing
                        """)
                .param("rowId", ids.newId())
                .param("sessionId", sessionId)
                .param("attempt", attempt)
                .param("key", folderKey)
                .param("step", complete.seq())
                .param("completedAt", Timestamp.from(complete.completedAt().truncatedTo(ChronoUnit.MICROS)))
                .param("now", Timestamp.from(store.now()))
                .param("size", size)
                .param("model", gpu.map(HostGpus.Gpu::model).orElse(null))
                .param("vram", gpu.map(HostGpus.Gpu::vramMb).orElse(null))
                .param(
                        "driver",
                        ran.flatMap(on -> gpus.driverVersion(on.hostId(), on.gpuUuid()))
                                .orElse(null))
                .param("image", ran.map(Ran::image).orElse(null))
                .param("contract", about.contract())
                .param("jobStep", about.step())
                .param("memory", about.memoryUsedMb())
                .param("cuda", about.cudaVersion())
                .param("frameworks", about.frameworks().isEmpty() ? null : json.writeValueAsString(about.frameworks()))
                .update();
        if (inserted == 1) {
            hints.changed(sessionId);
        }
    }

    private record Ran(
            UUID hostId, String gpuUuid, @Nullable String image) {}

    /** The job's own account of the checkpoint, each value only if it looks like what it says it is. */
    private About about(String key) {
        var bytes = storage.read(key, ABOUT_AT_MOST);
        if (bytes.isEmpty()) {
            return About.NOTHING;
        }
        try {
            var said = json.readTree(bytes.get());
            var frameworks = new TreeMap<String, String>();
            for (var named : said.path("frameworks").properties()) {
                var version = named.getValue().asString("");
                if (frameworks.size() < 12
                        && FRAMEWORK.matcher(named.getKey()).matches()
                        && VERSION.matcher(version).matches()) {
                    frameworks.put(named.getKey(), version);
                }
            }
            var cuda = said.path("cuda").asString("");
            long memory = said.path("memory_used_mb").asLong(0);
            long step = said.path("step").asLong(-1);
            long contract = said.path("contract").asLong(0);
            return new About(
                    contract > 0 && contract < 1000 ? (int) contract : null,
                    step >= 0 ? step : null,
                    memory > 0 && memory < 1_000_000 ? (int) memory : null,
                    VERSION.matcher(cuda).matches() ? cuda : null,
                    frameworks);
        } catch (JacksonException e) {
            return About.NOTHING;
        }
    }
}
