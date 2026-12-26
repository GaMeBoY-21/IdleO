package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Countries;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.EmailDeliverability;
import com.idleo.controlplane.identity.OpenToHeldAccounts;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import com.idleo.controlplane.identity.Side;
import com.idleo.controlplane.identity.UnreadNotifications;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own account. See the identity module's package documentation. */
@RestController
@RequestMapping("/v1/me")
class MeController {

    static final String INVALID = "That code isn't one we can accept.";
    static final String TOO_MANY = "Too many codes were tried. Wait an hour, then try again.";

    private final UserRepository users;
    private final InviteService invites;
    private final Clock clock;
    private final UnreadNotifications unread;
    private final EmailDeliverability deliverability;
    private final NoticeAcceptances notices;
    private final UserSides sides;
    private final SignOuts signOuts;
    private final AccountProfileStore profiles;
    private final Markets markets;
    private final String countryHeader;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;
    private final UsernameStore usernames;

    MeController(
            UserRepository users,
            InviteService invites,
            Clock clock,
            UnreadNotifications unread,
            EmailDeliverability deliverability,
            NoticeAcceptances notices,
            UserSides sides,
            SignOuts signOuts,
            AccountProfileStore profiles,
            @Lazy Markets markets,
            @Value("${markets.country-header}") String countryHeader,
            org.springframework.jdbc.core.simple.JdbcClient jdbc,
            UsernameStore usernames) {
        this.usernames = usernames;
        this.jdbc = jdbc;
        this.profiles = profiles;
        this.markets = markets;
        this.countryHeader = countryHeader;
        this.signOuts = signOuts;
        this.notices = notices;
        this.sides = sides;
        this.users = users;
        this.invites = invites;
        this.clock = clock;
        this.unread = unread;
        this.deliverability = deliverability;
    }

    private MeResponse response(User user, Authentication authentication) {
        return MeResponse.of(
                user,
                authentication,
                unread.countFor(user.id()),
                user.email() != null && deliverability.undeliverable(user.email()),
                NoticeStanding.of(notices.standing(user.id())),
                sides.of(user.id(), user.userStatus() == UserStatus.WAITING).stream()
                        .map(Side::code)
                        .toList(),
                region(user.id()),
                ways(user.id()),
                usernames.of(user.id()).orElse(null),
                usernames.nextChange(user.id()).orElse(null));
    }

    /**
     * How the account signs in (ADR 0068).
     *
     * @param phoneNumber the number the provider proved, in E.164; none until one is added
     * @param waysIn {@code google}, {@code email} and {@code phone}, as the provider last said
     * @param numberCheck {@code support} while top-ups, payouts and the ways in wait for support to check the account;
     *     {@code refused} once support found the number isn't the account's, so it can't sign in to it
     * @param password whether the person has chosen a password (ADR 0084); a code to the email signs in either way
     */
    record AccountWaysIn(
            @Nullable String phoneNumber,

            @ArraySchema(schema = @Schema(allowableValues = {"google", "email", "phone"}))
            List<String> waysIn,

            @Nullable @Schema(allowableValues = {"support", "refused"})
            String numberCheck,

            boolean password) {}

    private AccountWaysIn ways(UUID userId) {
        return jdbc.sql("select phone_number, ways_in, number_check, password_set_at is not null as password"
                        + " from identity.users where id = :id")
                .param("id", userId)
                .query((rs, n) -> new AccountWaysIn(
                        rs.getString("phone_number"),
                        WaysIn.codes(WaysIn.fromCodes(
                                (String[]) rs.getArray("ways_in").getArray())),
                        rs.getString("number_check"),
                        rs.getBoolean("password")))
                .single();
    }

    /**
     * Where the account is and how it reads (ADR 0066).
     *
     * @param said whether the person has said their country; until they have, it's India
     * @param renting whether renting is open there now, and {@code hosting} whether hosting is
     */
    record AccountRegion(
            String country,
            boolean said,
            String currency,
            String language,
            String timeZone,
            boolean renting,
            boolean hosting) {}

    private AccountRegion region(UUID userId) {
        var profile = profiles.of(userId);
        var market = markets.of(profile.country());
        return new AccountRegion(
                profile.country(),
                profiles.said(userId),
                profile.currencyCode(),
                profile.language().toLanguageTag(),
                profile.zone().getId(),
                market.renting(),
                market.hosting());
    }

    /**
     * Where the person is and how they read; what's left out stays. A country changes the account's currency, and is refused
     * once the account has money or a machine in another.
     */
    record RegionRequest(
            @Nullable @Matches("[A-Z]{2}") String country,

            @Nullable @Matches("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")
            String language,

            @Nullable @Size(max = 64) String timeZone) {}

    /** The country the request's address looks like, when the edge says; null when it doesn't. */
    private @Nullable String looksLike(HttpServletRequest request) {
        var value = countryHeader.isBlank() ? null : request.getHeader(countryHeader);
        return value != null && Countries.ALL.contains(value) ? value : null;
    }

    /**
     * Says where the person is: 403 {@code country-not-open} where nothing is open yet, 409 {@code country-change-refused}
     * while the account has money or a machine in its country. Only in a browser: a key can't move a person.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PutMapping("/region")
    @ApiResponse(
            responseCode = "200",
            description = "The account, where it is now",
            content = @Content(schema = @Schema(implementation = MeResponse.class)))
    MeResponse region(
            @AuthenticationPrincipal CurrentUser currentUser,
            Authentication authentication,
            HttpServletRequest http,
            @Valid @RequestBody RegionRequest request) {
        ZoneId zone = null;
        if (request.timeZone() != null) {
            try {
                zone = ZoneId.of(request.timeZone());
            } catch (DateTimeException unknown) {
                throw ApiProblem.invalid("timeZone", "isn't a time zone, like Europe/Berlin.");
            }
        }
        if (request.country() != null) {
            profiles.move(currentUser.id(), request.country(), looksLike(http));
        }
        if (request.language() != null || zone != null) {
            profiles.reads(
                    currentUser.id(),
                    request.language() == null ? null : Locale.forLanguageTag(request.language()),
                    zone);
        }
        return response(load(currentUser), authentication);
    }

    /**
     * The Terms and privacy notice in force (ADR 0037): their versions, whether this person has accepted both, whether
     * they have confirmed they're at least {@code minimumAge}. The app asks for both before anything else while {@code
     * accepted} is false.
     */
    record NoticeStanding(
            String termsVersion, String privacyVersion, boolean accepted, boolean ageConfirmed, int minimumAge) {

        static NoticeStanding of(NoticeAcceptances.Standing standing) {
            return new NoticeStanding(
                    standing.termsVersion(),
                    standing.privacyVersion(),
                    standing.accepted(),
                    standing.ageConfirmed(),
                    standing.minimumAge());
        }
    }

    /**
     * Accepting the versions read; {@code ageConfirmed} is "I'm at least the minimum age", required with the first
     * acceptance and ignored after. {@code country} is where they are (ADR 0066), said with it: the versions are its texts'.
     */
    record AcceptNoticesRequest(
            @NotBlank @Size(max = 40) String termsVersion,
            @NotBlank @Size(max = 40) String privacyVersion,
            boolean ageConfirmed,
            @Nullable @Matches("[A-Z]{2}") String country) {}

    /**
     * The account. {@code status} is {@code waiting} (no invite code yet), {@code active} or {@code
     * suspended}; {@code signInMethods} says how this token signed in: {@code google}, {@code email-link} (by the account's email: a
     * code, a link or a password, which the provider doesn't tell apart, so it proves none of them) or {@code phone}; {@code email} is the verified email, none for an account made by phone until one is added;
     * {@code emailUndeliverable} is true once mail to {@code email} hard-bounced, so the app asks the person to check
     * their address (ADR 0036). {@code username} is how others see the account (ADR 0077): null until it chooses one,
     * when the app asks for it before anything else; {@code usernameChangeableFrom} is when it can next change, null when
     * it can now.
     */
    record MeResponse(
            UUID id,
            @Nullable String email,
            @Nullable String displayName,
            String status,
            List<String> signInMethods,
            Instant createdAt,
            int unreadNotifications,
            boolean emailUndeliverable,
            NoticeStanding notices,

            @ArraySchema(schema = @Schema(allowableValues = {"renting", "hosting"}))
            List<String> unlocked,

            AccountRegion region,
            AccountWaysIn signIn,
            @Nullable String username,
            @Nullable Instant usernameChangeableFrom) {

        static MeResponse of(
                User user,
                Authentication authentication,
                int unreadNotifications,
                boolean emailUndeliverable,
                NoticeStanding notices,
                List<String> unlocked,
                AccountRegion region,
                AccountWaysIn signIn,
                @Nullable String username,
                @Nullable Instant usernameChangeableFrom) {
            return new MeResponse(
                    user.id(),
                    user.email(),
                    user.displayName(),
                    // A ban is not told apart from a suspension: the person is told the same either way (ADR 0038).
                    (user.userStatus() == UserStatus.BANNED ? UserStatus.SUSPENDED : user.userStatus()).dbValue(),
                    authentication instanceof IdentityAuthenticationToken token ? token.signInMethods() : List.of(),
                    user.createdAt(),
                    unreadNotifications,
                    emailUndeliverable,
                    notices,
                    unlocked,
                    region,
                    signIn,
                    username,
                    usernameChangeableFrom);
        }
    }

    /** The display name is 1 to 60 characters once the spaces around it are removed. */
    record ActivateRequest(@NotBlank @Size(max = 64) String code) {}

    record UpdateMeRequest(@NotBlank @Size(max = 60) String displayName) {

        UpdateMeRequest {
            displayName = displayName == null ? null : displayName.strip();
        }
    }

    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @GetMapping
    @ApiResponse(
            responseCode = "200",
            description = "The signed-in user, created on their first request",
            headers =
                    @Header(
                            name = "ETag",
                            description = "Send it back as If-Match to change the user",
                            schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = MeResponse.class)))
    ResponseEntity<MeResponse> get(@AuthenticationPrincipal CurrentUser currentUser, Authentication authentication) {
        var user = load(currentUser);
        return ResponseEntity.ok().eTag(etag(user)).body(response(user, authentication));
    }

    @OpenToWaitingUsers
    @PatchMapping
    @ApiResponse(
            responseCode = "200",
            description = "The changed user",
            headers =
                    @Header(
                            name = "ETag",
                            description = "The new version, for the next If-Match",
                            schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = MeResponse.class)))
    ResponseEntity<MeResponse> update(
            @AuthenticationPrincipal CurrentUser currentUser,
            Authentication authentication,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch,
            @Valid @RequestBody UpdateMeRequest request) {
        if (ifMatch == null || ifMatch.isBlank() || ifMatch.trim().equals("*")) {
            throw ApiProblem.of(Problem.VERSION_REQUIRED, "Send If-Match with the ETag from GET /v1/me.");
        }
        var user = load(currentUser);
        if (!matches(ifMatch, etag(user))) {
            throw stale();
        }
        try {
            var saved = users.save(user.withDisplayName(request.displayName(), Instant.now(clock)));
            return ResponseEntity.ok().eTag(etag(saved)).body(response(saved, authentication));
        } catch (OptimisticLockingFailureException concurrentChange) {
            throw stale();
        }
    }

    /**
     * Activates a waiting account with an invite code (ADR 0024), unlocking what the code unlocks: renting, hosting or
     * both (ADR 0058); an active account spends one to unlock the side it hasn't. 200 with the account, its {@code
     * unlocked} sides. A wrong, used or expired code is 400 {@code invite-invalid}, and the answer never says which. A
     * code that would unlock nothing new is answered 200 without being used.
     */
    @OpenToWaitingUsers
    @PostMapping("/activate")
    @ApiResponse(
            responseCode = "200",
            description = "The activated account",
            headers =
                    @Header(
                            name = "ETag",
                            description = "The new version, for the next If-Match",
                            schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = MeResponse.class)))
    ResponseEntity<MeResponse> activate(
            @AuthenticationPrincipal CurrentUser currentUser,
            Authentication authentication,
            @Valid @RequestBody ActivateRequest request) {
        switch (invites.activate(currentUser.id(), request.code())) {
            case INVALID -> throw ApiProblem.of(Problem.INVITE_INVALID, INVALID);
            case TOO_MANY_ATTEMPTS -> throw ApiProblem.of(Problem.TOO_MANY_ATTEMPTS, TOO_MANY);
            case ACTIVATED, UNLOCKED, ALREADY_ACTIVE -> {}
        }
        var user = load(currentUser);
        return ResponseEntity.ok().eTag(etag(user)).body(response(user, authentication));
    }

    /**
     * Ends every sign-in of the person's, this one too (ADR 0062): a token from a sign-in before now is refused from the
     * next request, on every device. Only in a browser, so a key can't sign its owner out; and open during maintenance,
     * since it only stops something.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @com.idleo.controlplane.OpenDuringMaintenance
    @PostMapping("/sign-out-everywhere")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    @ApiResponse(responseCode = "204", description = "Every sign-in before now is ended")
    void signOutEverywhere(@AuthenticationPrincipal CurrentUser currentUser) {
        signOuts.everywhere(currentUser.id());
    }

    /**
     * Accepts the Terms and privacy notice in force (ADR 0037), with the person's word that they're at least the
     * minimum age the first time. 409 {@code notices-changed} when the versions read aren't the ones in force; 422
     * {@code age-not-confirmed} without that word the first time. Accepting again changes nothing. Only in a browser:
     * a key can't agree for a person.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/notices")
    @ApiResponse(
            responseCode = "200",
            description = "The account, with its notices accepted",
            content = @Content(schema = @Schema(implementation = MeResponse.class)))
    MeResponse acceptNotices(
            @AuthenticationPrincipal CurrentUser currentUser,
            Authentication authentication,
            HttpServletRequest http,
            @Valid @RequestBody AcceptNoticesRequest request) {
        if (request.country() != null) {
            profiles.move(currentUser.id(), request.country(), looksLike(http));
        } else if (!markets.of(profiles.of(currentUser.id()).country()).open()) {
            throw Markets.notOpen(profiles.of(currentUser.id()).country());
        }
        switch (notices.accept(
                currentUser.id(), request.termsVersion(), request.privacyVersion(), request.ageConfirmed())) {
            case CHANGED ->
                throw ApiProblem.of(
                        Problem.NOTICES_CHANGED, "The Terms or privacy notice changed since you read them.");
            case AGE_NOT_CONFIRMED ->
                throw ApiProblem.of(Problem.AGE_NOT_CONFIRMED, "Confirm that you're at least the minimum age.");
            case ACCEPTED -> {}
        }
        return response(load(currentUser), authentication);
    }

    private User load(CurrentUser currentUser) {
        return users.findById(currentUser.id())
                .orElseThrow(() -> new IllegalStateException("signed-in user has no row"));
    }

    private static String etag(User user) {
        return "\"" + user.version() + "\"";
    }

    private static boolean matches(String ifMatch, String etag) {
        return Arrays.stream(ifMatch.split(",")).map(String::trim).anyMatch(etag::equals);
    }

    private static ApiProblem stale() {
        return ApiProblem.of(Problem.VERSION_STALE, "The account changed since you read it. GET /v1/me and try again.");
    }
}
