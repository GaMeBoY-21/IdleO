import { Check } from "lucide-react";
import { lazy, Suspense, useState } from "react";
import { ApiError } from "@/api/errors";
import { isRecentEnd, useRate, useRating, useSessionDisputes, type SessionRating } from "@/api/trust";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { useNow } from "@/lib/clock";
import { problemMessage } from "@/lib/problems";
import { isRatingTag, tagsFor, tagWords, type RatingTag } from "@/lib/rating-tags";
import { formatDateTime } from "@/lib/time";
import { StarRow } from "./StarRow";

const COMMENT_MAX = 500;
/** At 1 or 2 stars the caption offers a report instead. */
const REPORT_UP_TO = 2;

const ReportSheet = lazy(() => import("./ReportSheet").then((module) => ({ default: module.ReportSheet })));

/**
 * "How was it?" after a completed session (ADR 0028), the first thing on the end screen: five stars, and one tap
 * is enough: it rates at once. Then the quick tags of that kind, each saved as it's tapped; stars moved between 3 and 4
 * drop the other kind's. A comment waits behind "Add a comment", and the rating can be changed until 7 days after it was
 * given. At 1 or 2 stars the caption offers the report. The block is always the same height (a title, the stars, a
 * row of tags and one line), so what arrives moves nothing. A rating that has closed shows its stars and tags only;
 * while ratings are paused nothing is asked. Only we read the comment: the host never sees it, or who rated.
 */
export function Rating({
  sessionId,
  endedAt,
  enabled,
}: {
  sessionId: string;
  endedAt: string | null;
  enabled: boolean;
}) {
  const now = useNow("half-minute");
  const rating = useRating(sessionId, enabled, endedAt);
  const rate = useRate(sessionId);
  const reports = useSessionDisputes(sessionId, enabled);
  const [draft, setDraft] = useState<string | null>(null);
  const [reporting, setReporting] = useState(false);
  // The control plane notes a session's end a moment after the session changes; until it has, it says not-found.
  const unrecorded = rating.isError && rating.error instanceof ApiError && rating.error.status === 404;
  const current = rating.data;
  const known = current !== undefined;
  const paused = known && current.paused;
  const closed = known && !current.rateable;
  const open = known && !closed && !paused;
  const stars = current?.stars ?? null;
  const hasRating = stars !== null;
  const tags = (current?.tags ?? []).filter(isRatingTag);

  const commentOpen = draft !== null;
  const saved = current?.comment ?? "";

  // One tap rates, keeping the comment and the tags that still go with the stars (the server drops the others).
  const pick = (value: number) => rate.mutate({ stars: value, comment: saved });
  const toggle = (tag: RatingTag) => {
    if (stars !== null) {
      rate.mutate({
        stars,
        comment: saved,
        tags: tags.includes(tag) ? tags.filter((one) => one !== tag) : [...tags, tag],
      });
    }
  };
  const canReport =
    open &&
    stars !== null &&
    stars <= REPORT_UP_TO &&
    reports.data !== undefined &&
    reports.data.disputes.length === 0;

  return (
    <Tile
      as="section"
      aria-labelledby="rating-title"
      className="flex flex-col gap-1"
      data-state={closed ? "closed" : paused ? "paused" : "open"}
      data-rated={hasRating}
    >
      <h2 id="rating-title" className="text-section">
        {hasRating
          ? closed
            ? "You rated this session"
            : "Thanks for rating"
          : closed
            ? "Rating closed"
            : "How was it?"}
      </h2>
      <div className="row-end flex items-center justify-between gap-2">
        <StarRow
          value={stars}
          disabled={!open || rate.isPending}
          onPick={pick}
          label={hasRating ? `You gave ${stars} out of 5 stars` : "Rate this session out of 5 stars"}
        />
        {/* In the stars' own row, so it arriving adds no height. */}
        {open && hasRating && !commentOpen && (
          <Button
            variant="quiet"
            className="btn-start whitespace-nowrap"
            onClick={() => setDraft(saved)}
            data-testid="edit-comment"
          >
            {saved === "" ? "Add a comment" : "Edit comment"}
          </Button>
        )}
      </div>
      <TagRow
        shown={known && hasRating && (open || tags.length > 0)}
        choices={stars === null ? [] : open ? tagsFor(stars) : tags}
        chosen={tags}
        disabled={!open || rate.isPending}
        onToggle={toggle}
      />
      <Caption
        current={current}
        unrecorded={unrecorded}
        recent={isRecentEnd(endedAt, now)}
        loading={!known && !rating.isError}
        failed={rating.isError && !unrecorded}
        retry={() => void rating.refetch()}
        retrying={rating.isFetching}
        error={rate.isError ? problemMessage(rate.error) : null}
        onReport={canReport ? () => setReporting(true) : null}
      />
      {open && hasRating && commentOpen && (
        <CommentBox
          value={draft}
          onChange={setDraft}
          unchanged={draft.trim() === saved}
          saving={rate.isPending}
          onSave={() => rate.mutate({ stars, comment: draft.trim() })}
        />
      )}
      {reporting && (
        <Suspense fallback={null}>
          <ReportSheet sessionId={sessionId} open={reporting} onOpenChange={setReporting} />
        </Suspense>
      )}
    </Tile>
  );
}

/**
 * The quick tags as chips, the status chip's shape, each pressed or not and saved as it's tapped. The row keeps its
 * height when there's nothing to show, so the tags arriving after the first tap move nothing.
 */
function TagRow({
  shown,
  choices,
  chosen,
  disabled,
  onToggle,
}: {
  shown: boolean;
  choices: readonly RatingTag[];
  chosen: readonly RatingTag[];
  disabled: boolean;
  onToggle: (tag: RatingTag) => void;
}) {
  return (
    <div
      role="group"
      aria-label="What stood out"
      aria-hidden={!shown}
      data-testid="rating-tags"
      className={cn(
        "flex min-h-16 flex-wrap content-start gap-2 md:min-h-0",
        !shown && "invisible md:hidden",
      )}
    >
      {shown &&
        choices.map((tag) => {
          const pressed = chosen.includes(tag);
          return (
            <button
              key={tag}
              type="button"
              disabled={disabled}
              aria-pressed={pressed}
              data-tag={tag}
              onClick={() => onToggle(tag)}
              className={cn(
                "inline-flex h-7 items-center gap-1 rounded-tag px-2 text-caption font-medium whitespace-nowrap",
                pressed ? "bg-ink text-canvas" : "bg-surface-2 text-ink hover:bg-surface-3",
                "disabled:cursor-default",
              )}
            >
              {pressed && <Check aria-hidden="true" className="size-3" strokeWidth={2.5} />}
              <span>{tagWords(tag)}</span>
            </button>
          );
        })}
    </div>
  );
}

/** The one line under the stars: what happens next, until when it can change, why it can't, or the way to report. */
function Caption({
  current,
  unrecorded,
  recent,
  loading,
  failed,
  retry,
  retrying,
  error,
  onReport,
}: {
  current: SessionRating | undefined;
  unrecorded: boolean;
  recent: boolean;
  loading: boolean;
  failed: boolean;
  retry: () => void;
  retrying: boolean;
  error: string | null;
  onReport: (() => void) | null;
}) {
  if (loading) {
    return <SkeletonLine size="caption" width="w-1/2" />;
  }
  if (error !== null) {
    return (
      <p role="alert" className="min-h-4.5 text-caption text-danger">
        {error}
      </p>
    );
  }
  if (failed) {
    return (
      <p className="flex min-h-4.5 items-center gap-2 text-caption text-ink-subtle">
        We couldn&apos;t load your rating.
        <Button variant="quiet" busy={retrying} onClick={retry}>
          Try again
        </Button>
      </p>
    );
  }
  if (onReport !== null) {
    return (
      <p className="flex min-h-4.5 items-center gap-1 text-caption text-ink-subtle">
        Something went wrong?
        <button
          type="button"
          onClick={onReport}
          data-testid="rating-report"
          className="font-semibold text-ink underline underline-offset-2"
        >
          Report it
        </button>
      </p>
    );
  }
  let text: string;
  if (unrecorded || current === undefined) {
    text = recent ? "One moment: we're noting that it ended." : "This session can't be rated.";
  } else if (!current.rateable) {
    text =
      current.stars == null
        ? "Ratings close 7 days after a session ends."
        : `It closed on ${current.rateableUntil ? formatDateTime(current.rateableUntil) : "its last day"}.`;
  } else if (current.paused) {
    text = "Ratings are paused for now.";
  } else if (current.stars == null) {
    text = "Optional. It helps us look after hosts.";
  } else {
    text = `You can change it until ${current.rateableUntil ? formatDateTime(current.rateableUntil) : "7 days from now"}.`;
  }
  return <p className="min-h-4.5 text-caption text-ink-subtle">{text}</p>;
}

function CommentBox({
  value,
  onChange,
  unchanged,
  saving,
  onSave,
}: {
  value: string;
  onChange: (value: string) => void;
  unchanged: boolean;
  saving: boolean;
  onSave: () => void;
}) {
  return (
    <form
      className="flex flex-col gap-2 pt-1"
      onSubmit={(event) => {
        event.preventDefault();
        onSave();
      }}
    >
      <label htmlFor="rating-comment" className="text-small font-medium">
        Comment (optional)
      </label>
      <textarea
        id="rating-comment"
        value={value}
        rows={3}
        maxLength={COMMENT_MAX}
        onChange={(event) => onChange(event.target.value)}
        className="rounded-control bg-surface-2 px-4 py-4 text-body text-ink"
        aria-describedby="rating-comment-help"
      />
      <p id="rating-comment-help" className="text-caption text-ink-subtle">
        Only we read it. The host never sees it, or who you are.{" "}
        <span className="tabular">{value.length}</span>/{COMMENT_MAX}
      </p>
      <Button type="submit" variant="ghost" className="self-start" busy={saving} disabled={unchanged}>
        Save comment
      </Button>
    </form>
  );
}
