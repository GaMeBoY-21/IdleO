import { Archive, BellOff, Pin } from "lucide-react";
import { say } from "virtual:words";
import { useEffect, useState } from "react";
import { Link } from "wouter";
import {
  threadsOf,
  useMessagesStream,
  useThreads,
  useTypingThreads,
  type MessageThread,
} from "@/api/messages";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";
import { gpuName, matches, otherName, preview } from "./rules";
import { Ticks } from "./Tick";

/**
 * The person's conversations (ADR 0078, ADR 0082), the pinned and then the most recently active first: each the other
 * side's @username and the GPU they shared, the last message and how far it got, when, and how many are unread. The
 * list filters by username, and the archived ones are a button away. One panel, its own scroll on a laptop.
 */
export function ThreadList({ current }: { current: string | null }) {
  const [archived, setArchived] = useState(false);
  const [typed, setTyped] = useState("");
  const threads = useThreads(archived);
  const stream = useMessagesStream();
  const typing = useTypingThreads();
  const all = threadsOf(threads.data);
  const shown = all.filter((thread) => matches(thread, typed));
  const filtering = typed.trim() !== "";
  const stale = staleSince(threads);
  // The filter looks at every conversation, so the older pages load while there's something typed.
  const { hasNextPage, isFetchingNextPage, fetchNextPage } = threads;
  useEffect(() => {
    if (filtering && hasNextPage && !isFetchingNextPage) {
      void fetchNextPage();
    }
  }, [filtering, hasNextPage, isFetchingNextPage, fetchNextPage]);

  return (
    <section
      aria-label="Conversations"
      className="flex min-h-0 flex-1 flex-col overflow-hidden rounded-card border border-hairline bg-surface-1 xl:rounded-e-none xl:border-e-0"
    >
      {/* A stopped stream is said once: by the open conversation, when there is one. */}
      {(stale !== null || (stream.status === "down" && current === null)) && (
        <div className="border-b border-hairline px-4 py-2">
          <StaleNotice updatedAt={stale ?? stream.since} stream={stream.status === "down"} />
        </div>
      )}
      <div className="flex items-center gap-2 border-b border-hairline px-4 py-2">
        <input
          type="search"
          value={typed}
          aria-label="Find a conversation by username"
          placeholder={say("Find by username")}
          data-testid="filter-threads"
          onChange={(event) => setTyped(event.target.value)}
          className="min-h-control min-w-0 flex-1 rounded-control border border-control bg-canvas px-2 text-body text-ink placeholder:text-ink-tertiary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink pointer-coarse:min-h-touch"
        />
        <Button
          variant="ghost"
          aria-pressed={archived}
          data-testid="show-archived"
          onClick={() => setArchived(!archived)}
          className={cn(archived && "bg-surface-3 text-ink")}
        >
          <Archive aria-hidden="true" className="size-4" strokeWidth={1.75} />
          Archived
        </Button>
      </div>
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
      ) : all.length === 0 && archived ? (
        <p className="px-4 py-4 text-small text-ink-subtle">Nothing is archived.</p>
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
      ) : shown.length === 0 && !hasNextPage ? (
        <p className="px-4 py-4 text-small text-ink-subtle">No conversation with that username here.</p>
      ) : (
        <ul className="flex min-h-0 flex-1 flex-col overflow-y-auto">
          {shown.map((thread) => (
            <ThreadRow
              key={thread.id}
              thread={thread}
              current={thread.id === current}
              typing={typing[thread.id] !== undefined}
            />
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

function ThreadRow({
  thread,
  current,
  typing,
}: {
  thread: MessageThread;
  current: boolean;
  typing: boolean;
}) {
  const gpu = gpuName(thread.gpu);
  const unread = thread.unread > 0 || thread.markedUnread;
  const last = thread.lastMessage;
  return (
    <li className="border-b border-hairline last:border-b-0">
      <Link
        href={`/messages/?thread=${thread.id}`}
        data-testid="thread"
        aria-current={current ? "page" : undefined}
        className={cn(
          "flex min-h-touch flex-col gap-1 px-4 py-2 transition-colors duration-press",
          current ? "bg-surface-3" : "hover:bg-surface-2",
        )}
      >
        <span className="flex items-baseline gap-2">
          <span className={cn("min-w-0 truncate text-body", unread ? "font-semibold text-ink" : "text-ink")}>
            {otherName(thread)}
          </span>
          {gpu && <span className="min-w-0 truncate text-caption text-ink-subtle">{gpu}</span>}
          <span className="ms-auto flex shrink-0 items-center gap-2 text-caption text-ink-subtle">
            {thread.pinned && (
              <span role="img" aria-label="Pinned" className="self-center">
                <Pin aria-hidden="true" className="size-3.5" strokeWidth={1.75} />
              </span>
            )}
            {thread.mutedUntil && (
              <span role="img" aria-label="Muted" className="self-center">
                <BellOff aria-hidden="true" className="size-3.5" strokeWidth={1.75} />
              </span>
            )}
            <RelativeTime value={thread.activeAt} />
          </span>
        </span>
        <span className="flex items-center gap-2">
          {!typing && last?.state && !last.deleted && (
            <Ticks
              state={last.state}
              seenAt={last.seenAt}
              className={last.state === "seen" ? "" : "text-ink-subtle"}
            />
          )}
          <span className={cn("min-w-0 flex-1 truncate text-small", unread ? "text-ink" : "text-ink-subtle")}>
            {typing ? <span data-testid="typing">typing…</span> : <Preview thread={thread} />}
          </span>
          {thread.markedUnread && thread.unread === 0 && (
            <span role="img" aria-label="Marked unread" className="size-2.5 shrink-0 rounded-full bg-ink" />
          )}
          {thread.unread > 0 && (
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
