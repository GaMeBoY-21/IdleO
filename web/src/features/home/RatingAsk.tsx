import { Link } from "wouter";
import type { Session } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { useDismissRating, useRate, useRating } from "@/api/trust";
import { Button } from "@/components/ui/Button";
import { Tile } from "@/components/ui/Tile";
import { RelativeTime } from "@/components/ui/Time";
import { serviceOf } from "@/lib/catalog";
import { useNow } from "@/lib/clock";
import { problemMessage } from "@/lib/problems";
import { StarRow } from "@/features/session/StarRow";

type Catalog = components["schemas"]["TemplateList"];

/** A session is rated once it has run for a minute, within 7 days of its end (the control plane's rules, ADR 0028). */
const RATEABLE_AFTER_MS = 60_000;
const RATEABLE_FOR_MS = 7 * 24 * 60 * 60_000;

/** The latest session that ended well and ran a minute, ended within the 7 days it can be rated in. */
export function latestRateable(sessions: Session[], now: number): Session | undefined {
  return sessions
    .filter(
      (session) =>
        session.state === "COMPLETED" &&
        session.startedAt != null &&
        session.endedAt != null &&
        Date.parse(session.endedAt) - Date.parse(session.startedAt) >= RATEABLE_AFTER_MS &&
        now - Date.parse(session.endedAt) < RATEABLE_FOR_MS,
    )
    .sort((one, other) => Date.parse(other.endedAt!) - Date.parse(one.endedAt!))[0];
}

/**
 * Home's one ask for a rating (ADR 0028's addendum): the latest ended session, while it can be rated, hasn't been and
 * its renter hasn't said "Not now". One tap on a star rates it here; "Not now" is kept on the server, so it's gone on
 * every device. Nothing shows until the rating is known, and it sits last on Home, so it arriving moves nothing. While
 * ratings are paused it isn't there.
 */
export function RatingAsk({ sessions, catalog }: { sessions: Session[]; catalog: Catalog }) {
  const now = useNow("half-minute");
  const session = latestRateable(sessions, now);
  return session ? <Ask key={session.id} session={session} catalog={catalog} /> : null;
}

function Ask({ session, catalog }: { session: Session; catalog: Catalog }) {
  const rating = useRating(session.id);
  const rate = useRate(session.id);
  const dismiss = useDismissRating(session.id);
  const current = rating.data;
  if (current === undefined || !current.rateable || current.dismissed || current.paused) {
    return null;
  }
  const rated = current.stars != null;
  if (rated && !rate.isSuccess) {
    // Rated somewhere else: nothing to ask.
    return null;
  }
  const template = catalog.templates.find((candidate) => candidate.id === session.templateId);
  const name = serviceOf(catalog, session.templateId)?.name ?? template?.name ?? session.templateId;
  const failed = rate.isError ? rate.error : dismiss.isError ? dismiss.error : null;

  return (
    <Tile
      as="section"
      aria-labelledby="rating-ask-title"
      className="flex flex-wrap items-center gap-x-6 gap-y-1 py-2"
      data-testid="rating-ask"
    >
      <div className="flex min-w-0 flex-col">
        <h2 id="rating-ask-title" className="text-button">
          {rated ? "Thanks for rating" : "How was it?"}
        </h2>
        <span className="truncate text-small text-ink-subtle">
          {name} · <RelativeTime value={session.endedAt!} prefix="ended" />
        </span>
      </div>
      <div className="flex flex-1 flex-wrap items-center justify-between gap-2">
        <StarRow
          value={current.stars ?? null}
          disabled={rate.isPending || dismiss.isPending || rated}
          onPick={(stars) => rate.mutate({ stars, comment: "" })}
          label={rated ? `You gave ${current.stars} out of 5 stars` : `Rate ${name} out of 5 stars`}
        />
        {rated ? (
          <Link
            href={`/session/?id=${session.id}`}
            className="text-small font-semibold text-ink underline underline-offset-2"
          >
            Add tags or a comment
          </Link>
        ) : (
          <Button
            variant="quiet"
            busy={dismiss.isPending}
            disabled={rate.isPending}
            onClick={() => dismiss.mutate()}
            data-testid="rating-not-now"
          >
            Not now
          </Button>
        )}
      </div>
      {failed !== null && (
        <p role="alert" className="w-full text-small text-danger">
          {problemMessage(failed)}
        </p>
      )}
    </Tile>
  );
}
