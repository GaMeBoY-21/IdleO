import { Link } from "wouter";
import { itemsOf, unreadOf, useInbox, useMarkRead, type InboxItem } from "@/api/inbox";
import { Page } from "@/components/shell/AppShell";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { RelativeTime } from "@/components/ui/Time";
import { useAfterPaint } from "@/lib/after-first-screen";
import { AppLink } from "@/components/ui/AppLink";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";

/** A row is as tall whatever its words (its body always has room for two lines), so the list is its skeleton's height. */
const ROW = "flex items-start gap-4 px-2 py-2 xl:items-center";

/**
 * Notifications (ADR 0026): what the sessions and machines have told the person, newest first. Opening one goes to
 * what it's about and marks it read (and, with it, the older ones); "Mark all read" marks the lot. Unread ones are
 * bold, with a dot that also says so in words for a screen reader.
 */
export function Notifications() {
  useTitle("Notifications");
  // The list isn't what the screen paints first, so it's asked for once it has painted: a request made before the
  // first paint counts against the speed budgets (ADR 0018).
  const inbox = useInbox(useAfterPaint());
  const markRead = useMarkRead();
  const items = itemsOf(inbox.data);
  const unread = unreadOf(inbox.data) ?? 0;
  const since = staleSince(inbox);

  return (
    <Page title="Notifications">
      {/* On a phone, drawn with the screen and not with the list: the largest text there is at first paint, so the paint
          the speed budget times never waits for the list's words (ADR 0018). */}
      <p className="-mt-4 text-small text-ink-subtle xl:hidden">
        What your sessions and laptops have told you, newest first. The same words go by email, for the kinds
        you&apos;ve left on.
      </p>
      {since !== null && <StaleNotice updatedAt={since} />}
      <Tile as="section" aria-labelledby="notifications-title" className="flex flex-col gap-1">
        {/* On a phone the buttons have a line of their own: beside the count they were squeezed by its width. */}
        <div className="flex flex-col items-start gap-1 md:min-h-touch md:flex-row md:items-center md:justify-between md:gap-2">
          <h2 id="notifications-title" className="text-section">
            {unread > 0 ? `${unread} unread` : "All read"}
          </h2>
          <div className="flex items-center gap-2">
            <Link href="/account/" className={buttonClasses("ghost")}>
              Email settings
            </Link>
            <Button
              variant="ghost"
              disabled={unread === 0 || items.length === 0}
              why="Everything here is read already."
              busy={markRead.isPending}
              onClick={() => items[0] && markRead.mutate({ upTo: items[0].id })}
              data-testid="mark-read"
            >
              Mark all read
            </Button>
          </div>
        </div>
        {markRead.isError && (
          <p className="text-small text-danger" role="alert">
            {problemMessage(markRead.error)}
          </p>
        )}
        {inbox.data ? (
          <div className="flex flex-col gap-4">
            {items.length === 0 ? (
              <EmptyState panel title="Nothing yet">
                When a session finishes, stops or can&apos;t start, or a laptop of yours goes offline during
                one, it will be here, and by email if you&apos;ve left that on in Account.
              </EmptyState>
            ) : (
              <ul className="flex flex-col divide-y divide-hairline">
                {items.map((item) => (
                  <Row
                    key={item.id}
                    item={item}
                    onOpen={() => !item.read && markRead.mutate({ id: item.id })}
                  />
                ))}
              </ul>
            )}
            {inbox.hasNextPage && (
              <Button
                variant="ghost"
                className="self-center"
                busy={inbox.isFetchingNextPage}
                onClick={() => void inbox.fetchNextPage()}
                data-testid="show-more"
              >
                Show older
              </Button>
            )}
            {inbox.isFetchNextPageError && (
              <p className="text-small text-danger" role="alert">
                We couldn&apos;t load older notifications. Try again.
              </p>
            )}
          </div>
        ) : inbox.isError ? (
          <ErrorState
            error={inbox.error}
            what="your notifications"
            onRetry={() => void inbox.refetch()}
            retrying={inbox.isFetching}
          />
        ) : (
          <div
            className="flex flex-col divide-y divide-hairline"
            role="status"
            aria-label="Loading your notifications"
          >
            {[0, 1, 2].map((key) => (
              <div key={key} className={ROW}>
                <span aria-hidden="true" className="mt-2 size-2 shrink-0 xl:mt-0" />
                <div className="flex min-w-0 flex-1 flex-col gap-1 xl:flex-row xl:gap-2">
                  <SkeletonLine size="card" width="w-1/3" />
                  <div className="min-h-10 flex-1 xl:min-h-0">
                    <SkeletonLine size="small" width="w-1/2" />
                  </div>
                </div>
                <SkeletonLine size="caption" width="w-16" />
              </div>
            ))}
          </div>
        )}
      </Tile>
    </Page>
  );
}

/** One message; as a whole, the link to what it's about. */
export function Row({
  item,
  onOpen,
  stacked = false,
}: {
  item: InboxItem;
  onOpen: () => void;
  /** In the bell's panel: the title over one line of its words, at any width. */
  stacked?: boolean;
}) {
  if (stacked) {
    return (
      <li data-read={item.read} data-kind={item.kind}>
        <AppLink
          href={item.link}
          site={item.site}
          onClick={onOpen}
          className="flex items-start gap-2 rounded-control px-2 py-2 hover:bg-surface-2"
        >
          <span
            aria-hidden="true"
            className={cn("mt-2 size-2 shrink-0 rounded-full", item.read ? "bg-transparent" : "bg-live")}
          />
          <span className="flex min-w-0 flex-1 flex-col" title={item.body}>
            <span className="flex items-baseline justify-between gap-2">
              <span
                className={cn("truncate text-small", item.read ? "text-ink-muted" : "font-semibold text-ink")}
              >
                {item.read ? null : <span className="sr-only">Unread: </span>}
                {item.title}
              </span>
              <span className="shrink-0 text-caption text-ink-subtle tabular">
                <RelativeTime value={item.createdAt} />
              </span>
            </span>
            <span className="truncate text-caption text-ink-subtle">{item.body}</span>
          </span>
        </AppLink>
      </li>
    );
  }
  return (
    <li data-read={item.read} data-kind={item.kind}>
      <AppLink href={item.link} site={item.site} onClick={onOpen} className={cn(ROW, "hover:bg-surface-2")}>
        <span
          aria-hidden="true"
          className={cn(
            "mt-2 size-2 shrink-0 rounded-full xl:mt-0",
            item.read ? "bg-transparent" : "bg-live",
          )}
        />
        {/* A phone: the title over its line. A laptop: one line, as an inbox is, the whole of it on hover. */}
        <div
          className="flex min-w-0 flex-1 flex-col gap-1 xl:flex-row xl:items-baseline xl:gap-2"
          title={item.body}
        >
          <p
            className={cn(
              "shrink-0 truncate text-card xl:max-w-1/2",
              item.read ? "text-ink-muted" : "font-semibold",
            )}
          >
            {item.read ? null : <span className="sr-only">Unread: </span>}
            {item.title}
          </p>
          <p className="line-clamp-2 min-h-10 text-small text-ink-subtle xl:line-clamp-none xl:min-h-0 xl:truncate">
            {item.body}
          </p>
        </div>
        <p className="shrink-0 text-caption text-ink-subtle tabular">
          <RelativeTime value={item.createdAt} />
        </p>
      </AppLink>
    </li>
  );
}
