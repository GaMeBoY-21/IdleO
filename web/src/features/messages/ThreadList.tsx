import { Link } from "wouter";
import { threadsOf, useMessagesStream, useThreads, type MessageThread } from "@/api/messages";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";
import { gpuName, otherName, preview } from "./rules";

/**
 * The person's conversations, the most recently active first (ADR 0078): each the other side's @username and the GPU
 * they shared, the last message, when, and how many are unread. One panel, its own scroll on a laptop.
 */
export function ThreadList({ current }: { current: string | null }) {
  const threads = useThreads();
  const stream = useMessagesStream();
  const all = threadsOf(threads.data);
  const stale = staleSince(threads);

  return (
    <section
      aria-label="Conversations"
      className="flex min-h-0 flex-1 flex-col overflow-hidden rounded-card border border-hairline bg-surface-1"
    >
      {/* A stopped stream is said once: by the open conversation, when there is one. */}
      {(stale !== null || (stream.status === "down" && current === null)) && (
        <div className="border-b border-hairline px-4 py-2">
          <StaleNotice updatedAt={stale ?? stream.since} stream={stream.status === "down"} />
        </div>
      )}
      {threads.isPending ? (
        <ul aria-busy="true" className="flex flex-col">
          {[0, 1, 2, 3].map((row) => (
            <li key={row} className="flex flex-col gap-1 border-b border-hairline px-4 py-4">
              <SkeletonLine size="body" width="w-32" />
              <SkeletonLine size="small" width="w-56" />
            </li>
          ))}
        </ul>
      ) : threads.isError ? (
        <div className="px-4 py-4">
          <ErrorState
            error={threads.error}
            what="your conversations"
            onRetry={() => void threads.refetch()}
            retrying={threads.isRefetching}
          />
        </div>
      ) : all.length === 0 ? (
        <div className="px-4 py-4">
          <EmptyState
            title="No messages yet"
            action={
              <Link
                href={nav.side === "renting" ? "/sessions/" : "/laptops/"}
                className={cn(buttonClasses("primary"), "xl:hidden")}
              >
                {nav.side === "renting" ? "Your sessions" : "Your laptops"}
              </Link>
            }
          >
            {nav.side === "renting"
              ? "A conversation opens after a session with a host. Message them from the session's page."
              : "A conversation opens after a renter's session on one of your laptops."}
          </EmptyState>
        </div>
      ) : (
        <ul className="flex min-h-0 flex-1 flex-col overflow-y-auto">
          {all.map((thread) => (
            <ThreadRow key={thread.id} thread={thread} current={thread.id === current} />
          ))}
          {threads.hasNextPage && (
            <li className="px-4 py-4">
              <Button
                variant="ghost"
                busy={threads.isFetchingNextPage}
                onClick={() => void threads.fetchNextPage()}
              >
                Show older conversations
              </Button>
            </li>
          )}
        </ul>
      )}
    </section>
  );
}

function ThreadRow({ thread, current }: { thread: MessageThread; current: boolean }) {
  const gpu = gpuName(thread.gpu);
  const unread = thread.unread > 0;
  return (
    <li className="border-b border-hairline last:border-b-0">
      <Link
        href={`/messages/?thread=${thread.id}`}
        data-testid="thread"
        aria-current={current ? "page" : undefined}
        className={cn(
          "flex min-h-touch flex-col gap-1 px-4 py-4 transition-colors duration-press",
          current ? "bg-surface-3" : "hover:bg-surface-2",
        )}
      >
        <span className="flex items-baseline gap-2">
          <span className={cn("min-w-0 truncate text-body", unread ? "font-semibold text-ink" : "text-ink")}>
            {otherName(thread)}
          </span>
          {gpu && <span className="min-w-0 truncate text-caption text-ink-subtle">{gpu}</span>}
          <span className="ms-auto shrink-0 text-caption text-ink-subtle">
            <RelativeTime value={thread.activeAt} />
          </span>
        </span>
        <span className="flex items-center gap-2">
          <span className={cn("min-w-0 flex-1 truncate text-small", unread ? "text-ink" : "text-ink-subtle")}>
            <Preview thread={thread} />
          </span>
          {unread && (
            <span
              aria-label={`${thread.unread} unread`}
              className="flex h-4 min-w-4 shrink-0 items-center justify-center rounded-full bg-ink px-1 text-caption font-medium text-canvas tabular"
            >
              {thread.unread > 99 ? "99+" : thread.unread}
            </span>
          )}
        </span>
      </Link>
    </li>
  );
}

/** The last message in a line: our own words translated, what a person typed never. */
function Preview({ thread }: { thread: MessageThread }) {
  const shown = preview(thread);
  if ("note" in shown) {
    return <>{shown.note}</>;
  }
  return shown.mine ? (
    <>
      You: <span translate="no">{shown.typed}</span>
    </>
  ) : (
    <span translate="no">{shown.typed}</span>
  );
}
