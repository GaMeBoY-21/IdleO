import { Link } from "wouter";
import type { Session } from "@/api/queries";
import { PageTitle } from "@/components/ui/Headers";
import { Banner } from "@/components/ui/Banner";
import { buttonClasses } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { StatusChip } from "@/components/ui/StatusChip";
import { Tile } from "@/components/ui/Tile";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { ending } from "@/lib/endings";
import { runAgainHref } from "@/lib/sessions";
import { useAfterPaint } from "@/lib/after-first-screen";
import { formatDuration } from "@/lib/time";
import { ActionFoot } from "./Actions";
import { FIT_FRAME } from "@/components/shell/Layout";
import { LogsLater } from "./LogsLater";
import { Outputs, type OutputsOf } from "./Outputs";
import { Rating } from "./Rating";
import { ReportRow } from "./ReportRow";
import { MessageRow } from "@/features/messages/MessageRow";

/** A session is rated once it has run for a minute (the control plane's rule, ADR 0028). */
const RATEABLE_AFTER_MS = 60_000;

const HEADLINES: Record<string, string> = {
  FAILED: "It stopped with an error",
  CANCELLED: "Cancelled",
  NO_HOST_FREE: "No GPU was free",
  ENDED_REFUNDED: "Ended and refunded",
};

/**
 * A session that has ended. Completed: "Done", the final charge in the raised card and how long it ran, its outputs in the
 * card with "Download outputs" as the one primary action, "How was it?" above them, "Report a problem" and "Run again". Failed,
 * cancelled or never matched: why in plain words, the charge (often nothing), what was saved of its outputs if it ran, and "Try
 * again", which opens the GPUs, renting filled from it. The charge is "so far" until the API says it's settled. On a laptop that card is a band across the top,
 * the outputs and the log under it, and the report and the rating beside them.
 */
export function Ended({
  session,
  templateName,
  laptop,
  offered,
}: {
  session: Session;
  templateName: string;
  laptop: boolean;
  /** Whether its service is one Home offers: only those get "Run again" and "Try again". */
  offered: boolean;
}) {
  const done = session.state === "COMPLETED";
  const last = session.events.at(-1)?.reason;
  // What it has to download: all of a finished job's outputs, and what was saved of one that ran and failed or was stopped.
  const outputsOf: OutputsOf | null = done
    ? last === "stopped"
      ? "stopped"
      : "finished"
    : session.state === "FAILED" && session.startedAt != null
      ? "failed"
      : null;
  const stoppedFor = session.events.find((event) => event.state === "FINISHING")?.reason;
  const why = done
    ? stoppedFor === "credit_exhausted" || stoppedFor === "max_spend_reached"
      ? ending(stoppedFor)
      : null
    : ending(session.state === "CANCELLED" ? last : (session.errorCode ?? last));
  const ran =
    session.startedAt && session.endedAt ? `ran ${formatDuration(session.startedAt, session.endedAt)}` : null;
  // Ratings and reports ask the control plane, which isn't needed to paint the session: after its first paint.
  const painted = useAfterPaint();
  const { startedAt, endedAt } = session;
  const canRate =
    done &&
    startedAt != null &&
    endedAt != null &&
    Date.parse(endedAt) - Date.parse(startedAt) >= RATEABLE_AFTER_MS;
  // One cancelled before it ran left nothing to report; one that failed to start can still be reported.
  const canReport = startedAt != null || session.state !== "CANCELLED";

  // A finished session's "Run again" is plain, at the end of its tiles: its one primary action, Download, is in the
  // outputs tile. Only "Try again" is held at the foot of a phone, where nothing else is.
  const runAgain = (
    <Link href={runAgainHref(session)} className={buttonClasses("ghost", true, true)} data-testid="again">
      Run again
    </Link>
  );
  const foot = !offered ? null : done ? (
    runAgain
  ) : (
    <ActionFoot laptop={laptop} note={null}>
      <Link href={runAgainHref(session)} className={buttonClasses("primary", true, true)} data-testid="again">
        Try again
      </Link>
    </ActionFoot>
  );

  const facts = (
    <p className="text-small text-ink-subtle">
      {templateName}
      {/* "ran 2 min" is a sentence of its own, apart from the dot before it. */}
      {ran && " · "}
      {ran && <span>{ran}</span>}
      {session.endedAt && (
        <>
          {" · "}
          <RelativeTime value={session.endedAt} prefix="ended" />
        </>
      )}
    </p>
  );
  const charge = (
    <Tile tone="raised" className="flex flex-col gap-4">
      <div className="flex flex-col gap-2">
        {!done && (
          <span className="self-start">
            <StatusChip domain="session" state={session.state} />
          </span>
        )}
        <PageTitle variant="panel">{done ? "Done" : (HEADLINES[session.state] ?? "Ended")}</PageTitle>
        {facts}
      </div>
      {why && !done && (
        <div className="flex max-w-prose flex-col gap-1">
          <p className="text-card font-semibold">{why.sentence}</p>
          <p className="text-body text-ink-subtle">{why.next}</p>
        </div>
      )}
      <Charge session={session} laptop={laptop} />
    </Tile>
  );
  const banner = why && done && (
    <Banner tone="info">
      {why.sentence} {why.next}
    </Banner>
  );
  // "How was it?" leads, above the outputs; the report and the message to the host follow them.
  const rating = canRate && <Rating sessionId={session.id} endedAt={endedAt} enabled={painted} />;
  const feedback = (canReport || session.startedAt) && (
    <>
      {canReport && <ReportRow sessionId={session.id} enabled={painted} />}
      {session.startedAt && <MessageRow sessionId={session.id} to="host" enabled={painted} />}
    </>
  );

  if (!laptop) {
    return (
      <>
        {banner}
        {charge}
        {rating}
        {feedback}
        {session.startedAt && <LogsLater id={session.id} settled={session.settled} laptop={false} />}
        {outputsOf === "failed" && <Outputs id={session.id} of="failed" />}
        {foot}
        {done && outputsOf && <Outputs id={session.id} of={outputsOf} />}
      </>
    );
  }
  // What it was, what it cost and the way to run it again in one band; under it the outputs with the one Download and the
  // log, and beside them the report, the message and the rating (last, so its tags push nothing).
  const log = session.startedAt && <LogsLater id={session.id} settled={session.settled} laptop />;
  return (
    <div className={cn(FIT_FRAME, "flex flex-col gap-4")}>
      {banner}
      <Tile className="flex flex-wrap items-center justify-between gap-x-8 gap-y-4">
        <div className="flex min-w-0 flex-col gap-1">
          {!done && (
            <span className="self-start">
              <StatusChip domain="session" state={session.state} />
            </span>
          )}
          <PageTitle>{done ? "Done" : (HEADLINES[session.state] ?? "Ended")}</PageTitle>
          {facts}
          {why && !done && (
            <p className="max-w-prose pt-1 text-body">
              <span className="font-medium">{why.sentence}</span>{" "}
              <span className="text-ink-subtle">{why.next}</span>
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-x-8 gap-y-4">
          <Charge session={session} laptop />
          {offered && (
            <Link
              href={runAgainHref(session)}
              className={buttonClasses(done ? "secondary" : "primary")}
              data-testid="again"
            >
              {done ? "Run again" : "Try again"}
            </Link>
          )}
        </div>
      </Tile>
      {log ? (
        <div className="grid grid-cols-1 items-start gap-4 xl:cols-ended">
          <div className="flex min-w-0 flex-col gap-4">
            {outputsOf ? (
              <Outputs id={session.id} of={outputsOf}>
                {log}
              </Outputs>
            ) : (
              log
            )}
          </div>
          <div className="flex min-w-0 flex-col gap-4">
            {feedback && <div className="stack">{feedback}</div>}
            {rating}
          </div>
        </div>
      ) : (
        feedback
      )}
    </div>
  );
}

/** The final charge, big, or "Nothing was charged"; until it's settled, what it has cost so far. */
function Charge({ session, laptop }: { session: Session; laptop: boolean }) {
  if (!session.settled) {
    return (
      <p className="flex flex-col gap-1">
        <Money
          paise={session.chargedPaise + session.accruedPaise}
          className={cn("", laptop ? "text-hero" : "text-timer")}
        />
        <span className="text-small text-ink-subtle">so far · working out the final charge</span>
      </p>
    );
  }
  if (session.chargedPaise === 0) {
    return (
      <p className="text-section" data-testid="charged" data-paise={0}>
        Nothing was charged
      </p>
    );
  }
  return (
    <p className="flex flex-col gap-1" data-testid="charged" data-paise={session.chargedPaise}>
      <Money paise={session.chargedPaise} className={cn("", laptop ? "text-hero" : "text-timer")} />
      <span className="text-small text-ink-subtle">Charged</span>
    </p>
  );
}
