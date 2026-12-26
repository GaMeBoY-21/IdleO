import { Link } from "wouter";
import { itemsOf, unreadOf, useInbox, useMarkRead } from "@/api/inbox";
import { Page } from "@/components/shell/AppShell";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";
import { Row, ROW } from "./Row";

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
