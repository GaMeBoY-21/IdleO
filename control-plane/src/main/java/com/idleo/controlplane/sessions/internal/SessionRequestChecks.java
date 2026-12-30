package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ApiProblem.FieldError;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.images.CheckedImages;
import com.idleo.controlplane.sessions.CreateSessionRequest;
import com.idleo.controlplane.sessions.SessionRequests;
import com.idleo.controlplane.sessions.Template;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The one check of a booking against its template (ADR 0019, ADR 0022), for booking and quoting alike.
 *
 * <ul>
 *   <li>The template exists; GPU memory ({@link SessionVram}, from the model's size when the template says so) and
 *       runtime fit it; the preset answers pass {@link SessionPresets} and the
 *       parameters {@link SessionParams}.
 *   <li>Each input is one the template names, and exactly one of an upload or a link of a kind it takes ({@code
 *       input-not-accepted}); every required one is given ({@code input-required}). Problems name the input, {@code
 *       inputs.<name>}.
 *   <li>An upload must be the renter's own ({@code not-found} otherwise), ready ({@code upload-not-ready}), and no
 *       larger than the input takes ({@code input-too-large}).
 *   <li>A link must pass {@link InputLinks}. The job fetches it inside its sandbox; the agent never does.
 *   <li>What the job reaches on the internet (ADR 0081): {@code packages} or {@code none}, and with {@code packages} up to
 *       {@link InternetSites#MOST_ADDED} sites the renter adds, each a site's name or {@code *.} and one level, never an
 *       address or a whole public suffix ({@code site-not-allowed}, naming {@code internet.sites[i]}).
 *   <li>No parameter holds what looks like a token ({@link PastedTokens}), and each secret named is the renter's own
 *       ({@link JobSecrets#check}).
 *   <li>A template that runs the renter's own image (ADR 0042) needs {@code imageId}: one of theirs, checked and not
 *       blocked ({@link CheckedImages#forBooking}); any other template takes none. A command typed for an image without
 *       {@code /bin/sh} is refused, since it couldn't run.
 * </ul>
 */
@Component
class SessionRequestChecks implements SessionRequests {

    private final TemplateCatalog catalog;
    private final UploadStore uploads;
    private final UploadFileStore files;
    private final UploadBytes bytes;
    private final UploadPace pace;
    private final CheckedImages images;
    private final StorageFreeTier freeTier;
    private final JobSecrets secrets;

    SessionRequestChecks(
            TemplateCatalog catalog,
            UploadStore uploads,
            UploadFileStore files,
            UploadBytes bytes,
            UploadPace pace,
            CheckedImages images,
            StorageFreeTier freeTier,
            JobSecrets secrets) {
        this.secrets = secrets;
        this.catalog = catalog;
        this.uploads = uploads;
        this.files = files;
        this.bytes = bytes;
        this.pace = pace;
        this.images = images;
        this.freeTier = freeTier;
    }

    @Override
    public Checked check(UUID renterId, CreateSessionRequest request, boolean inputMayWait) {
        if (!inputMayWait) {
            // A job writes its checkpoints, outputs and logs to storage.
            freeTier.requireRoom(0);
        }
        var template = catalog.find(request.templateId())
                .orElseThrow(
                        () -> ApiProblem.invalid("templateId", "There is no template " + request.templateId() + "."));
        var waitsForAll = new ArrayList<String>();
        var inputs = inputs(renterId, template, request.inputs(), inputMayWait, waitsForAll);
        var held = inputs.stream()
                .filter(input -> input.uploadId() != null)
                .map(input -> uploads.find(input.uploadId()).orElseThrow())
                .toList();
        var arriving = arriving(held, waitsForAll);
        if (!inputMayWait && arriving != null && !arriving.open()) {
            throw notYet(arriving, waitsForAll);
        }
        int needed = SessionVram.needed(template, inputs);
        int vram = request.vramNeededMb() == null ? SessionVram.unasked(template, needed) : request.vramNeededMb();
        if (vram < needed) {
            throw ApiProblem.invalid(
                    "vramNeededMb",
                    needed == template.minVramMb()
                            ? "must be at least the template's " + needed + " MB."
                            : "must be at least the " + needed + " MB the uploaded model needs.");
        }
        var maxRuntime = request.maxRuntimeSeconds() == null
                ? template.defaultMaxRuntime()
                : Duration.ofSeconds(request.maxRuntimeSeconds());
        if (maxRuntime.compareTo(template.maxRuntimeCap()) > 0) {
            throw ApiProblem.invalid(
                    "maxRuntimeSeconds",
                    "must be at most the template's " + template.maxRuntimeCap().toSeconds() + " seconds.");
        }
        var presets = SessionPresets.resolve(template, request.presets());
        var params = SessionParams.resolve(template, request.params(), SessionPresets.values(template, presets));
        PastedTokens.refuse(params);
        var env = SessionParams.env(
                params,
                inputs.stream()
                        .map(input -> new SessionStore.Input(input.name(), input.uploadId(), input.url()))
                        .toList());
        var image = image(renterId, template, request.imageId());
        if (image != null && !image.hasShell() && OwnImageJobs.command(params) != null) {
            throw ApiProblem.invalid(
                    "params." + OwnImageJobs.COMMAND,
                    "Your image has no /bin/sh, so a typed command can't run; leave it empty to run the image's own.");
        }
        long imageBytes = image == null ? 0 : image.compressedBytes() + image.unpackedBytes();
        int disk = SessionDisk.neededMb(
                template, inputs.stream().mapToLong(Input::uploadBytes).sum() + imageBytes);
        return new Checked(
                template,
                vram,
                disk,
                maxRuntime,
                params,
                presets,
                inputs,
                env,
                image,
                internet(request.internet()),
                secrets.check(
                        renterId,
                        request.secrets(),
                        // Only an image left to run its own entrypoint has no command of ours to set a variable from.
                        !template.ownImage() || OwnImageJobs.command(params) != null),
                held.stream().anyMatch(UploadStore.Upload::inPieces),
                arriving);
    }

    /**
     * When a booking whose uploads are still arriving can be made: once the rest should take no longer than renting
     * opens at, or, when a file's contents must be checked first, once it's all there. Null when nothing is arriving.
     */
    private @Nullable Arriving arriving(List<UploadStore.Upload> held, List<String> waitsForAll) {
        var pending = held.stream()
                .filter(upload -> upload.status() == UploadStore.Status.PENDING)
                .toList();
        if (pending.isEmpty()) {
            return null;
        }
        var wait = waitsForAll.isEmpty() ? pace.untilRenting(pending) : pace.left(pending);
        // Rounded up, so it never says it's open before it is.
        return new Arriving(
                wait.map(left -> Math.ceilDiv(left.toMillis(), 1000L)).orElse(null));
    }

    private static ApiProblem notYet(Arriving arriving, List<String> waitsForAll) {
        var when = arriving.opensInSeconds() == null
                ? "You can rent once we've seen how fast your upload is"
                : "You can rent in about " + Math.max(1, Math.ceilDiv(arriving.opensInSeconds(), 60L)) + " min";
        var why = waitsForAll.isEmpty()
                ? ": your files are still going up."
                : ": a zip's contents are checked once all of it is here.";
        return ApiProblem.of(
                Problem.UPLOAD_NOT_READY,
                when + why,
                waitsForAll.stream()
                        .map(field -> new FieldError(field, "is checked once all of it has arrived."))
                        .toList());
    }

    /** What the job reaches, checked: the default list unless the renter chose none, and their sites as kept. */
    private static CreateSessionRequest.Internet internet(CreateSessionRequest.@Nullable Internet given) {
        var mode = given == null || given.mode() == null ? SessionStore.JobInternet.PACKAGES : given.mode();
        var sites = given == null || given.sites() == null ? List.<String>of() : given.sites();
        if (sites.isEmpty()) {
            return new CreateSessionRequest.Internet(mode, List.of());
        }
        if (SessionStore.JobInternet.NONE.equals(mode)) {
            throw siteNotAllowed(
                    "internet.sites",
                    "With no internet, a job reaches only its inputs' sites. Leave these out, or choose package sites.");
        }
        if (sites.size() > InternetSites.MOST_ADDED) {
            throw siteNotAllowed(
                    "internet.sites",
                    "A booking adds at most " + InternetSites.MOST_ADDED + " sites; this adds " + sites.size() + ".");
        }
        var kept = new java.util.LinkedHashSet<String>();
        for (int i = 0; i < sites.size(); i++) {
            var site = sites.get(i);
            switch (InternetSites.check(site == null ? "" : site)) {
                case InternetSites.Checked.Site(var name) -> kept.add(name);
                case InternetSites.Checked.Refused(var why) ->
                    throw siteNotAllowed("internet.sites[" + i + "]", site + ": " + why);
            }
        }
        return new CreateSessionRequest.Internet(mode, List.copyOf(kept));
    }

    private static ApiProblem siteNotAllowed(String field, String why) {
        return ApiProblem.of(Problem.SITE_NOT_ALLOWED, why, List.of(new FieldError(field, why)));
    }

    /** The renter's own image for a template that runs one; none for any other. */
    private CheckedImages.@Nullable Image image(UUID renterId, Template template, @Nullable UUID imageId) {
        if (!template.ownImage()) {
            if (imageId != null) {
                throw ApiProblem.invalid(
                        "imageId", "Template " + template.id() + " runs its own image; leave this out.");
            }
            return null;
        }
        if (imageId == null) {
            throw ApiProblem.invalid(
                    "imageId", "Template " + template.id() + " runs your own image: name one you've checked.");
        }
        return images.forBooking(renterId, imageId);
    }

    /** The inputs given, checked, in the template's order. */
    private List<Input> inputs(
            UUID renterId,
            Template template,
            @Nullable Map<String, CreateSessionRequest.SessionInput> given,
            boolean inputMayWait,
            List<String> waitsForAll) {
        var values = given == null ? Map.<String, CreateSessionRequest.SessionInput>of() : given;
        var malformed = new ArrayList<FieldError>();
        values.keySet().stream()
                .filter(name -> template.input(name).isEmpty())
                .sorted()
                .forEach(name -> malformed.add(
                        new FieldError("inputs." + name, "isn't an input of template " + template.id() + ".")));
        values.forEach((name, value) -> {
            if (value == null || (value.uploadId() == null) == (value.url() == null)) {
                malformed.add(new FieldError("inputs." + name, "must be exactly one of an uploadId or a url."));
            }
        });
        if (!malformed.isEmpty()) {
            throw ApiProblem.invalid("The inputs don't fit template " + template.id() + ".", malformed);
        }
        var missing = template.inputs().stream()
                .filter(input -> input.required() && !values.containsKey(input.name()))
                .map(input -> new FieldError("inputs." + input.name(), "is required: " + kinds(input) + "."))
                .toList();
        if (!missing.isEmpty() && !inputMayWait) {
            throw ApiProblem.of(
                    Problem.INPUT_REQUIRED, "Template " + template.id() + " needs every required input.", missing);
        }
        var checked = new ArrayList<Input>();
        for (var input : template.inputs()) {
            var value = values.get(input.name());
            if (value == null) {
                continue;
            }
            var field = "inputs." + input.name();
            if (value.uploadId() != null) {
                if (!input.upload()) {
                    throw notAccepted(field, "takes a link, not an upload.");
                }
                var upload = upload(renterId, value.uploadId(), input, field, waitsForAll);
                checked.add(new Input(input.name(), upload.id(), null, upload.sizeBytes()));
            } else {
                var url = java.util.Objects.requireNonNull(value.url());
                if (!input.link()) {
                    throw notAccepted(field, "takes an upload, not a link.");
                }
                InputLinks.problem(url).ifPresent(problem -> {
                    throw ApiProblem.invalid(field + ".url", problem);
                });
                checked.add(new Input(input.name(), null, url, 0));
            }
        }
        return checked;
    }

    private UploadStore.Upload upload(
            UUID renterId, UUID uploadId, Template.Input input, String field, List<String> waitsForAll) {
        var upload = uploads.find(uploadId)
                .filter(found -> found.userId().equals(renterId))
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "No such upload."));
        // One still arriving in pieces can be an input: whether it can be booked yet is for how long is left.
        if (upload.status() != UploadStore.Status.READY
                && !(upload.status() == UploadStore.Status.PENDING && upload.inPieces())) {
            throw ApiProblem.of(
                    Problem.UPLOAD_NOT_READY,
                    "Upload " + uploadId + " is " + UploadService.status(upload)
                            + "; only a ready one can be an input.",
                    List.of(new FieldError(field, "isn't ready.")));
        }
        if (input.kind() == Template.InputKind.FILE && upload.fileCount() != 1) {
            throw ApiProblem.of(
                    Problem.INPUT_NOT_ACCEPTED,
                    input.label() + " takes one file; upload " + uploadId + " has " + upload.fileCount() + ".",
                    List.of(new FieldError(field, "takes one file, not a folder.")));
        }
        content(upload, input, field, waitsForAll);
        long limit = input.maxSizeBytes() == null ? Long.MAX_VALUE : input.maxSizeBytes();
        if (upload.sizeBytes() > limit) {
            throw ApiProblem.of(
                    Problem.INPUT_TOO_LARGE,
                    "Upload " + uploadId + " is " + upload.sizeBytes() + " bytes; " + input.label() + " takes at most "
                            + limit + ".",
                    List.of(new FieldError(field, "is larger than this input takes.")));
        }
        return upload;
    }

    /**
     * What the upload holds against the input's rules ({@code input-not-usable}): its files' paths, or, for a folder
     * input given one zip, the names in the zip's directory, read by range from storage. A zip still arriving is checked
     * once it's all there, and its field noted.
     */
    private void content(UploadStore.Upload upload, Template.Input input, String field, List<String> waitsForAll) {
        if (input.mustContain().isEmpty()) {
            return;
        }
        var held = files.files(upload.id());
        var paths = held.stream().map(UploadFileStore.UploadFile::storedPath).toList();
        if (InputContent.isZip(input, paths)) {
            var zip = held.get(0);
            if (upload.status() == UploadStore.Status.PENDING) {
                waitsForAll.add(field);
                return;
            }
            try {
                paths = ZipDirectory.names((from, length) -> bytes.read(upload, zip, from, length), zip.sizeBytes());
            } catch (ZipDirectory.Unreadable | software.amazon.awssdk.core.exception.SdkException unreadable) {
                throw notUsable(field, InputContent.UNREADABLE_ZIP);
            }
        }
        InputContent.problem(input, paths).ifPresent(words -> {
            throw notUsable(field, words);
        });
    }

    private static ApiProblem notUsable(String field, String words) {
        return ApiProblem.of(Problem.INPUT_NOT_USABLE, words, List.of(new FieldError(field, words)));
    }

    private static ApiProblem notAccepted(String field, String why) {
        return ApiProblem.of(Problem.INPUT_NOT_ACCEPTED, "This input " + why, List.of(new FieldError(field, why)));
    }

    private static String kinds(Template.Input input) {
        if (input.upload() && input.link()) {
            return "an upload or an https link";
        }
        return input.upload() ? "an upload" : "an https link";
    }
}
