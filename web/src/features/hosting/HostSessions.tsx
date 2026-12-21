import { MessageSquare } from "lucide-react";
import { Link } from "wouter";
import { useHost, useHostSessions, type HostSession } from "@/api/hosting";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { Tile } from "@/components/ui/Tile";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatMinutes, outcomeLabel } from "@/lib/hosting";
import { sessionInternetLine } from "@/lib/machine-privacy";
import { useTitle } from "@/lib/title";
import { HostFlow } from "@/components/shell/HostFlow";
import { useHostId } from "@/lib/use-host-id";
import { HOST_PATHS, laptopPath } from "@/sites/host/paths";

const ROW = "flex min-h-18 items-center gap-2 py-4";

/**
 * The sessions a machine ran, newest first, a page at a time (docs/design/hosting/): what ran, when, for how long, what
 * it earned and how it ended. Never who it ran for.
 */
export function HostSessions() {
  const id = useHostId();
  const host = useHost(id);
  const pages = useHostSessions(id ?? "", id !== null);
  const sessions = pages.data?.pages.flatMap((page) => page.sessions);
  const since = staleSince(pages);
  useTitle("Sessions it ran");
  const back = id ? laptopPath(id) : HOST_PATHS.home;

  return (
    <HostFlow
      back={back}
      backLabel={host.data?.name ?? "Hosting"}
      title="Sessions it ran"
      lede="What ran here and what each earned. Renters are never named."
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      {id === null ? (
        <EmptyState title="No laptop chosen">Choose one from Laptops.</EmptyState>
      ) : sessions ? (
        sessions.length === 0 ? (
          <EmptyState panel title="Nothing has run here yet">
            What each earns shows here. Renters are never named.
          </EmptyState>
        ) : (
          <div className="flex flex-col gap-4">
            <Tile as="div" className="px-4 py-0">
              <ul className="flex flex-col divide-y divide-hairline">
                {sessions.map((session) => (
                  <SessionRow key={session.id} session={session} />
                ))}
              </ul>
            </Tile>
            {pages.hasNextPage && (
              <Button
                variant="ghost"
                className="self-center"
                busy={pages.isFetchingNextPage}
                onClick={() => void pages.fetchNextPage()}
              >
                Show more
              </Button>
            )}
            {pages.isFetchNextPageError && (
              <p className="text-small text-danger" role="alert">
                We couldn&apos;t load more sessions. Try again.
              </p>
            )}
          </div>
        )
      ) : pages.isError ? (
        <ErrorState
          error={pages.error}
          what="the sessions it ran"
          onRetry={() => void pages.refetch()}
          retrying={pages.isFetching}
        />
      ) : (
        <Tile
          as="div"
          role="status"
          aria-label="Loading the sessions it ran"
          className="flex flex-col divide-y divide-hairline px-4 py-0"
        >
          {[0, 1, 2, 3].map((key) => (
            <div key={key} className={ROW}>
              <div className="flex flex-1 flex-col gap-1">
                <SkeletonLine size="card" width="w-1/2" />
                <SkeletonLine size="small" width="w-2/3" />
              </div>
              <SkeletonLine size="card" width="w-1/4" />
            </div>
          ))}
        </Tile>
      )}
    </HostFlow>
  );
}

function SessionRow({ session }: { session: HostSession }) {
  const running = session.outcome === "running";
  return (
    <li className={ROW} data-state={session.outcome}>
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <p className="text-card font-semibold break-words">
          {session.runningLabel} · {formatMinutes(session.minutes)}
        </p>
        <p className="text-small text-ink-subtle">
          <RelativeTime value={session.startedAt} /> · {outcomeLabel(session)} ·{" "}
          {sessionInternetLine(session.internet)}
        </p>
      </div>
      <p className={cn("text-card font-semibold tabular", session.earnedPaise > 0 && "text-live")}>
        <span className="sr-only">Earned </span>
        {session.earnedPaise > 0 && <span aria-hidden="true">+</span>}
        <Money paise={session.earnedPaise} />
        {running && <span className="sr-only"> so far</span>}
      </p>
      <Link
        href={`${HOST_PATHS.messages}?session=${session.id}`}
        aria-label="Message the renter"
        title="Message the renter"
        data-testid="message-other"
        className="flex size-control shrink-0 items-center justify-center rounded-control border border-hairline text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch"
      >
        <MessageSquare aria-hidden="true" className="size-4" strokeWidth={1.75} />
      </Link>
    </li>
  );
}
