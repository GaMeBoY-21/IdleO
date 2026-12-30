package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.sessions.CreateSessionRequest;
import com.idleo.controlplane.sessions.PlatformJobs;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Our own jobs (ADR 0093), through the same {@link UploadService} and {@link SessionService} as a renter's. */
@Service
class PlatformJobService implements PlatformJobs {

    private static final String PROGRAM = "main.py";

    /** "Run your code": the template a renter's own Python folder runs on. */
    private final String templateId;

    private final TemplateCatalog catalog;
    private final UploadService uploads;
    private final UploadStore store;
    private final UploadFileStore files;
    private final UploadProperties properties;
    private final SessionStorage storage;
    private final SessionService sessions;
    private final TransactionTemplate transactions;
    private final JdbcClient jdbc;

    PlatformJobService(
            TemplateCatalog catalog,
            UploadService uploads,
            UploadStore store,
            UploadFileStore files,
            UploadProperties properties,
            SessionStorage storage,
            SessionService sessions,
            PlatformTransactionManager transactionManager,
            JdbcClient jdbc,
            @Value("${sessions.platform-jobs.template}") String templateId) {
        this.templateId = templateId;
        this.catalog = catalog;
        this.uploads = uploads;
        this.store = store;
        this.files = files;
        this.properties = properties;
        this.storage = storage;
        this.sessions = sessions;
        this.transactions = new TransactionTemplate(transactionManager);
        this.jdbc = jdbc;
    }

    @Override
    public boolean offered() {
        return catalog.find(templateId).isPresent();
    }

    @Override
    public UUID book(UUID account, Job job) {
        var template = catalog.find(templateId)
                .orElseThrow(() -> ApiProblem.invalid("templateId", "There is no template " + templateId + "."));
        var upload = upload(account, job);
        var request = new CreateSessionRequest(
                templateId,
                null,
                job.maxSpend(),
                template.minVramMb(),
                Math.toIntExact(job.maxRuntime().toSeconds()),
                Map.of("command", "python " + PROGRAM),
                null,
                Map.of("code", new CreateSessionRequest.SessionInput(upload, null)),
                null,
                null,
                null,
                null,
                null,
                job.gpu(),
                job.pricePerHour(),
                "stop",
                null);
        return sessions.create(account, job.key().toString(), request).session().id();
    }

    /** The job's folder as a ready upload of the account's: put in storage from here, where a renter's browser sends parts. */
    private UUID upload(UUID account, Job job) {
        var content = job.program().getBytes(StandardCharsets.UTF_8);
        var upload = uploads.create(
                        account,
                        job.key().toString(),
                        job.folder(),
                        List.of(new UploadService.FileSpec(PROGRAM, content.length)),
                        false)
                .upload();
        if (upload.status() == UploadStore.Status.PENDING) {
            storage.write(files.files(upload.id()).getFirst().objectKey(), content);
            transactions.executeWithoutResult(status -> {
                if (store.lock(upload.id()).orElseThrow().status() != UploadStore.Status.PENDING) {
                    return;
                }
                var now = uploads.now();
                files.completed(files.files(upload.id()).getFirst(), now);
                store.finish(upload.id(), UploadStore.Status.READY, now, now.plus(properties.readyTtl()));
            });
        }
        return upload.id();
    }

    @Override
    public boolean rentersWait(UUID account) {
        return jdbc.sql("""
                        select exists (select 1 from sessions.sessions
                                       where state = 'REQUESTED' and renter_id <> :account)
                        """).param("account", account).query(Boolean.class).single();
    }

    @Override
    public void stop(UUID account, UUID sessionId) {
        var state = sessions.owned(account, sessionId).state();
        if (state == SessionState.RUNNING) {
            sessions.stop(account, sessionId, false);
        } else if (state == SessionState.REQUESTED
                || state == SessionState.MATCHED
                || state == SessionState.PROVISIONING) {
            sessions.cancel(account, sessionId);
        }
    }
}
