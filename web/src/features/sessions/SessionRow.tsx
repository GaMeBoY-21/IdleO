import { gpuName } from "@/lib/gpu";
import { cn } from "@/lib/cn";
import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
import { isLive, useTemplateName, type Session } from "@/api/queries";
import { Money } from "@/components/ui/Money";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { StatusChip } from "@/components/ui/StatusChip";
import { Tile } from "@/components/ui/Tile";
import { Elapsed, RelativeTime } from "@/components/ui/Time";
import { costSoFar } from "@/lib/sessions";
import { formatDuration } from "@/lib/time";

/**
 * One session in a list, as one card that is a link (web/DESIGN.md "Workspace"): a volt dot when it is live,
 * its template's whole name, which wraps and is never cut off; its state; when it started, relative; how long it has
 * run, ticking while it's live; and its cost so far, or its final charge.
 */
export function SessionRow({ session }: { session: Session }) {
  const templateName = useTemplateName();
  const live = isLive(session);
  return (
    <li>
      <Link
        href={`/session/?id=${session.id}`}
        className="tile-motion flex min-h-18 items-center gap-2 rounded-card border border-hairline bg-surface-1 px-4 py-4"
      >
        {live && (
          <span aria-hidden="true" className="size-3 shrink-0 rounded-full bg-live ring-1 ring-live/30" />
        )}
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="text-card font-semibold break-words">{templateName(session.templateId)}</p>
          <p className="text-small text-ink-subtle">
            {session.startedAt ? (
              <>
                <RelativeTime value={session.startedAt} prefix="Started" />
                {" · "}
                <span className="sr-only">{live ? "running for" : "ran for"} </span>
                {live ? (
                  <Elapsed from={session.startedAt} />
                ) : (
                  <span className="tabular">
                    {formatDuration(session.startedAt, session.endedAt ?? session.startedAt)}
                  </span>
                )}
              </>
            ) : (
              <RelativeTime value={session.createdAt} prefix="Rented" />
            )}
          </p>
        </div>
        <div className="flex shrink-0 flex-col items-end gap-1">
          <StatusChip domain="session" state={session.state} />
          <p className="text-small tabular">
            <span className="sr-only">{live ? "Cost so far" : "Charged"} </span>
            <Money paise={live ? costSoFar(session) : session.chargedPaise} className="font-semibold" />
            {live && <span className="text-ink-subtle"> so far</span>}
          </p>
        </div>
        <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
      </Link>
    </li>
  );
}

/**
 * The laptop's table of sessions (web/DESIGN.md "Lists"): no box around it, a 36 px row (44 on a tablet) for each session as a link,
 * with its columns under a quiet header: what, when it started, how long, its state and what it cost. Each column is as wide
 * as what's in it, in any language and currency, and the service has the rest; below a laptop's width the two times leave it room.
 */
const COLUMNS = "col-span-full grid grid-cols-subgrid items-center";

export function SessionTable({ sessions }: { sessions: Session[] }) {
  return (
    <div className="grid cols-sessions gap-x-4 xl:gap-x-8">
      <div
        aria-hidden="true"
        className={cn(COLUMNS, "border-b border-hairline py-2 text-caption font-medium text-ink-subtle")}
      >
        <span>Service</span>
        <span className="max-xl:hidden">GPU</span>
        <span className="max-xl:hidden">Started</span>
        <span className="max-xl:hidden">Time</span>
        <span>State</span>
        <span className="text-end">Charge</span>
        <span className="size-5" />
      </div>
      <ul className={cn(COLUMNS, "divide-y divide-hairline")}>
        {sessions.map((session) => (
          <TableRow key={session.id} session={session} />
        ))}
      </ul>
    </div>
  );
}

function TableRow({ session }: { session: Session }) {
  const templateName = useTemplateName();
  const live = isLive(session);
  return (
    <li className={COLUMNS}>
      <Link
        href={`/session/?id=${session.id}`}
        className={cn(
          COLUMNS,
          "min-h-9 py-1 transition-colors pointer-coarse:min-h-touch duration-press hover:bg-surface-2",
        )}
      >
        <span className="truncate text-button text-ink" title={templateName(session.templateId)}>
          {templateName(session.templateId)}
        </span>
        <span
          className="truncate text-small text-ink-muted max-xl:hidden"
          title={session.gpu ? gpuName(session.gpu.model) : undefined}
        >
          {session.gpu ? gpuName(session.gpu.model) : "–"}
        </span>
        <span className="text-small whitespace-nowrap text-ink-subtle max-xl:hidden">
          {session.startedAt ? (
            <RelativeTime value={session.startedAt} />
          ) : (
            <RelativeTime value={session.createdAt} prefix="Rented" />
          )}
        </span>
        <span className="text-small whitespace-nowrap tabular max-xl:hidden">
          {session.startedAt ? (
            <>
              <span className="sr-only">{live ? "running for" : "ran for"} </span>
              {live ? (
                <Elapsed from={session.startedAt} />
              ) : (
                formatDuration(session.startedAt, session.endedAt ?? session.startedAt)
              )}
            </>
          ) : (
            "–"
          )}
        </span>
        <span className="flex items-center">
          <StatusChip domain="session" state={session.state} />
        </span>
        <p className="text-end text-small whitespace-nowrap tabular">
          <span className="sr-only">{live ? "Cost so far" : "Charged"} </span>
          <Money paise={live ? costSoFar(session) : session.chargedPaise} className="text-ink" />
          {live && <span className="text-ink-subtle"> so far</span>}
        </p>
        <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
      </Link>
    </li>
  );
}

export function SessionList({ sessions }: { sessions: Session[] }) {
  return (
    <ul className="flex flex-col gap-2">
      {sessions.map((session) => (
        <SessionRow key={session.id} session={session} />
      ))}
    </ul>
  );
}

/** Rows of exactly a loaded row's height, so the list arriving moves nothing below it. */
export function SessionRowsSkeleton({ rows = 3, table = false }: { rows?: number; table?: boolean }) {
  if (table) {
    return (
      <Tile as="div" className="flex flex-col px-6 py-2">
        <div aria-hidden="true" className="min-h-10 border-b border-hairline" />
        {Array.from({ length: rows }, (_, key) => (
          <div
            key={key}
            className="flex min-h-18 items-center gap-4 border-b border-hairline px-4 py-4 last:border-0"
          >
            <SkeletonLine size="card" width="w-1/3" />
          </div>
        ))}
      </Tile>
    );
  }
  return (
    <div className="flex flex-col gap-2">
      {Array.from({ length: rows }, (_, key) => (
        <div
          key={key}
          className="flex min-h-18 items-center gap-2 rounded-card border border-hairline bg-surface-1 px-4 py-4"
        >
          <div className="flex flex-1 flex-col gap-1">
            <SkeletonLine size="card" width="w-1/2" />
            <SkeletonLine size="small" width="w-2/3" />
          </div>
          <Skeleton className="h-14 w-1/4" />
          <span aria-hidden="true" className="size-5 shrink-0" />
        </div>
      ))}
    </div>
  );
}
