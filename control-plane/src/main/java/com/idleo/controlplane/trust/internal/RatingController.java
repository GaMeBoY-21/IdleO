package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A renter rates a session they ran (ADR 0028), with quick tags if they like, or says "Not now". Another person's
 * session, or one that hasn't ended, is {@code not-found}. While the {@code ratings} flag is paused (ADR 0056) a rating,
 * a change and a dismissal are refused; reading one isn't.
 */
@RestController
@RequestMapping("/v1/sessions/{id}/rating")
class RatingController {

    private final Ratings ratings;
    private final Flags flags;

    RatingController(Ratings ratings, Flags flags) {
        this.ratings = ratings;
        this.flags = flags;
    }

    /**
     * @param stars 1 to 5
     * @param comment up to 500 characters, read only by us, never by the host; empty or left out for none
     * @param tags the quick tags it has from now: good ones (fast, stable, started-quickly, as-described) with 4 or 5
     *     stars, problems (slow, disconnected, slow-to-start, not-as-described) with 1 to 3; left out keeps the ones it
     *     had that still fit the stars
     */
    record RatingRequest(
            @NotNull @Min(1) @Max(5) Integer stars,
            @Size(max = Ratings.MAX_COMMENT) @Nullable String comment,

            @ArraySchema(
                    schema =
                            @Schema(
                                    allowableValues = {
                                        "fast",
                                        "stable",
                                        "started-quickly",
                                        "as-described",
                                        "slow",
                                        "disconnected",
                                        "slow-to-start",
                                        "not-as-described"
                                    }))
            @Size(max = 8)
            @Nullable
            List<String> tags) {}

    /**
     * A session's rating and whether it can be given or changed now.
     *
     * @param rateable it can be rated, or its rating changed, now
     * @param rateableUntil when that closes: 7 days after the session ended, or after the rating was given; empty if it
     *     can't be rated at all, because it didn't run for a minute
     * @param stars empty until it's rated
     * @param tags its quick tags; empty until some are tapped
     * @param ratedAt when the rating was first given
     * @param dismissed its renter said "Not now" to being asked
     * @param paused ratings are paused for now (the {@code ratings} flag): the app doesn't ask
     */
    record SessionRating(
            UUID sessionId,
            boolean rateable,
            @Nullable Instant rateableUntil,
            @Nullable Integer stars,
            @Nullable String comment,
            List<String> tags,
            @Nullable Instant ratedAt,
            @Nullable Instant changedAt,
            boolean dismissed,
            boolean paused) {}

    @NeedsKeyScope(KeyScope.SESSION_READ)
    @GetMapping
    SessionRating get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return ratings.standing(user.id(), id).map(this::view).orElseThrow(RatingController::notFound);
    }

    /**
     * Rates the session, or changes its rating. 409 {@code session-not-rateable} if it didn't run for a minute, {@code
     * rating-closed} once the 7 days have passed; 422 on {@code tags} for an unknown tag or one of the other kind.
     */
    @NeedsKeyScope(KeyScope.SESSION_WRITE)
    @PostMapping
    SessionRating rate(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody RatingRequest request) {
        flags.require(Flag.RATINGS);
        if (request.comment() != null && request.comment().strip().length() > Ratings.MAX_COMMENT) {
            throw ApiProblem.invalid("comment", "must be at most " + Ratings.MAX_COMMENT + " characters.");
        }
        var tags = tags(request.tags());
        return switch (ratings.rate(user.id(), id, request.stars(), request.comment(), tags)) {
            case Ratings.Outcome.Rated rated -> view(rated.standing());
            case Ratings.Outcome.NotFound _ -> throw notFound();
            case Ratings.Outcome.NotRateable _ ->
                throw ApiProblem.of(Problem.SESSION_NOT_RATEABLE, "This session didn't run for a minute.");
            case Ratings.Outcome.Closed closed ->
                throw ApiProblem.of(Problem.RATING_CLOSED, "Rating this session closed at " + closed.closedAt() + ".");
            case Ratings.Outcome.WrongTags wrong ->
                throw ApiProblem.invalid(
                        "tags",
                        (request.stars() >= RatingTag.GOOD_FROM
                                        ? "4 or 5 stars take only good tags, not "
                                        : "1 to 3 stars take only problem tags, not ")
                                + String.join(
                                        ", ",
                                        wrong.tags().stream()
                                                .map(RatingTag::key)
                                                .toList())
                                + ".");
        };
    }

    /** "Not now": the app stops asking for this session's rating, on every device, and no reminder is sent. */
    @NeedsKeyScope(KeyScope.SESSION_WRITE)
    @PostMapping("/dismiss")
    ResponseEntity<Void> dismiss(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        flags.require(Flag.RATINGS);
        if (!ratings.dismiss(user.id(), id)) {
            throw notFound();
        }
        return ResponseEntity.noContent().build();
    }

    private static @Nullable Set<RatingTag> tags(@Nullable List<String> asked) {
        if (asked == null) {
            return null;
        }
        var tags = EnumSet.noneOf(RatingTag.class);
        for (var key : asked) {
            tags.add(RatingTag.of(key)
                    .orElseThrow(() -> ApiProblem.invalid("tags", "\"" + key + "\" isn't a quick tag.")));
        }
        return tags;
    }

    private SessionRating view(Ratings.Standing standing) {
        var rating = standing.rating();
        return new SessionRating(
                standing.sessionId(),
                standing.rateable(),
                standing.rateableUntil(),
                rating == null ? null : rating.stars(),
                rating == null ? null : rating.comment(),
                rating == null
                        ? List.of()
                        : rating.tags().stream().map(RatingTag::key).toList(),
                rating == null ? null : rating.ratedAt(),
                rating == null ? null : rating.changedAt(),
                standing.dismissed(),
                flags.paused(Flag.RATINGS));
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no ended session with that id.");
    }
}
