import { MessageSquare } from "lucide-react";
import { Link } from "wouter";
import { useHost, useHostSessions, type HostSession } from "@/api/hosting";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatMinutes, outcomeLabel } from "@/lib/hosting";
import { sessionInternetLine } from "@/lib/machine-privacy";
import { useTitle } from "@/lib/title";
import { HostFlow } from "@/components/shell/HostFlow";
import { useHostId } from "@/lib/use-host-id";
import { HOST_PATHS, laptopPath } from "@/sites/host/paths";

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
      backLabel="Laptop"
      title="Sessions it ran"
      lede={`What ran on ${host.data?.name ?? "this laptop"}: what each was charged, our fee and yours. Renters are never named.`}
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      {id === null ? (
        <EmptyState title="No laptop chosen">Choose one from Laptops.</EmptyState>
      ) : sessions?.length === 0 ? (
        <EmptyState panel title="Nothing has run here yet">
          What each earns shows here.
        </EmptyState>
      ) : pages.isError && !sessions ? (
        <ErrorState
          error={pages.error}
          what="the sessions it ran"
          onRetry={() => void pages.refetch()}
          retrying={pages.isFetching}
        />
      ) : (
        <div className="flex flex-col gap-4">
          {!sessions && <span role="status" aria-label="Loading the sessions it ran" className="sr-only" />}
          <DataTable fixed caption="The sessions it ran" columns={COLUMNS}>
            {sessions
              ? sessions.map((session) => <SessionRow key={session.id} session={session} />)
              : [0, 1, 2, 3].map((key) => (
                  <DataRow key={key} aria-hidden="true">
                    <DataCell>
                      <SkeletonLine size="small" width="w-32" />
                    </DataCell>
                    <DataCell className={WIDE} />
                    <DataCell className={WIDE} />
                    <DataCell className={WIDE} />
                    <DataCell className={WIDE} />
                    <DataCell>
                      <SkeletonLine size="small" width="w-16" />
                    </DataCell>
                    <DataCell />
                  </DataRow>
                ))}
          </DataTable>
          {pages.hasNextPage && (
            <Button
              variant="secondary"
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
      )}
    </HostFlow>
  );
}

/** Below 1200 px a row says these under what ran, where the columns would have no room. */
const WIDE = "hidden xl:table-cell";
const COLUMNS: readonly Column[] = [
  { label: "What" },
  { label: "Started", width: cn("w-32", WIDE) },
  { label: "Ran for", width: cn("w-24", WIDE) },
  { label: "How it ended", width: cn("w-1/5", WIDE) },
  { label: "Internet", width: cn("w-1/5", WIDE) },
  { label: "Yours", width: "w-28 md:w-40", numeric: true },
  { label: "Message", width: "w-16 md:w-20", numeric: true },
];

function SessionRow({ session }: { session: HostSession }) {
  const running = session.outcome === "running";
  const ended = outcomeLabel(session);
  // Its column says what it is, and on a phone the words do.
  const internet = sessionInternetLine(session.internet).replace(/^Internet: /, "");
  return (
    <DataRow data-state={session.outcome}>
      <DataCell>
        <span className="font-medium break-words text-ink">{session.runningLabel}</span>
        <span className="block text-caption text-ink-subtle xl:hidden">
          {formatMinutes(session.minutes)} · <RelativeTime value={session.startedAt} /> · {ended} · {internet}
        </span>
      </DataCell>
      <DataCell className={cn(WIDE, "text-ink-subtle")}>
        <RelativeTime value={session.startedAt} />
      </DataCell>
      <DataCell className={cn(WIDE, "tabular")}>{formatMinutes(session.minutes)}</DataCell>
      <DataCell
        className={cn(
          WIDE,
          session.outcome === "failed" ? "text-danger" : running ? "text-ink" : "text-ink-subtle",
        )}
      >
        {ended}
      </DataCell>
      <DataCell className={cn(WIDE, "text-ink-subtle")}>
        {internet.charAt(0).toUpperCase() + internet.slice(1)}
      </DataCell>
      <DataCell numeric className={"font-medium text-ink"}>
        <span className="sr-only">Earned </span>
        {session.earnedPaise > 0 && <span aria-hidden="true">+</span>}
        <Money paise={session.earnedPaise} />
        {running && <span className="sr-only"> so far</span>}
        <Split session={session} />
      </DataCell>
      <DataCell numeric>
        <Link
          href={`${HOST_PATHS.messages}?session=${session.id}`}
          aria-label="Message the renter"
          title="Message the renter"
          data-testid="message-other"
          className="inline-flex size-7 items-center justify-center rounded-control text-ink-subtle hover:bg-surface-3 hover:text-ink pointer-coarse:size-touch"
        >
          <MessageSquare aria-hidden="true" className="size-4" strokeWidth={1.75} />
        </Link>
      </DataCell>
    </DataRow>
  );
}

/** What the renter was charged for this laptop's minutes, before tax, our fee of it, and what was refunded since. */
function Split({ session }: { session: HostSession }) {
  if (session.chargedPaise === null || session.chargedPaise === undefined) {
    return null;
  }
  return (
    <span className="block text-caption font-normal text-ink-subtle" data-testid="split">
      <span className="block">
        Charged <Money paise={session.chargedPaise} />
      </span>
      <span className="block">
        Our fee <Money paise={session.feePaise ?? 0} />
      </span>
      {session.refundedAfterPaise > 0 && (
        <span className="block">
          Refunded since <Money paise={session.refundedAfterPaise} />
        </span>
      )}
    </span>
  );
}
