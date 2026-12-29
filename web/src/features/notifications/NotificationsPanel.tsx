import { useContext, useEffect, useRef } from "react";
import { Link } from "wouter";
import { InboxSourceContext, itemsOf, unreadOf, useInbox, useMarkRead } from "@/api/inbox";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState } from "@/components/ui/States";
import { problemMessage } from "@/lib/problems";
import { Row } from "./Row";

/**
 * The bell's panel on a laptop (as GitHub's, Linear's and Vercel's are): the newest messages under the bell, over the
 * page, never a page of their own. Escape, a click outside or opening one closes it; "See all" is the full list, for a
 * phone and for history. The console has no such page: its panel holds every notice, a page more at a time, and on a
 * phone it's as wide as the screen. Loaded only once the bell is pressed, so the shell carries none of it.
 */
export function NotificationsPanel({ onClose }: { onClose: () => void }) {
  const inbox = useInbox();
  const markRead = useMarkRead();
  const { page } = useContext(InboxSourceContext);
  const all = itemsOf(inbox.data);
  const items = page === null ? all : all.slice(0, 12);
  const unread = unreadOf(inbox.data) ?? 0;
  const panel = useRef<HTMLElement>(null);

  useEffect(() => {
    panel.current?.focus();
    const key = (event: KeyboardEvent) => event.key === "Escape" && onClose();
    const click = (event: PointerEvent) => {
      const target = event.target as Node;
      if (panel.current && !panel.current.contains(target) && !(target as Element).closest("[data-bell]")) {
        onClose();
      }
    };
    window.addEventListener("keydown", key);
    window.addEventListener("pointerdown", click);
    return () => {
      window.removeEventListener("keydown", key);
      window.removeEventListener("pointerdown", click);
    };
  }, [onClose]);

  return (
    <section
      ref={panel}
      aria-label="Notifications"
      data-testid="notifications-panel"
      tabIndex={-1}
      className="fixed inset-x-4 top-header z-popover mt-2 flex max-h-bell-panel flex-col md:absolute md:inset-x-auto md:end-0 md:top-full md:w-96 rounded-panel border border-hairline-strong bg-surface-1 shadow-menu outline-none"
    >
      <div className="flex items-center justify-between gap-2 border-b border-hairline px-4 py-2">
        <p className="text-small font-semibold text-ink">
          Notifications{unread > 0 && <span className="ms-2 text-ink-subtle tabular">{unread} unread</span>}
        </p>
        <Button
          variant="ghost"
          data-testid="mark-all-read"
          disabled={unread === 0 || items.length === 0}
          why="Everything here is read already."
          busy={markRead.isPending}
          onClick={() => items[0] && markRead.mutate({ upTo: items[0].id })}
        >
          Mark all read
        </Button>
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto p-2">
        {markRead.isError && (
          <p className="px-2 py-1 text-small text-danger" role="alert">
            {problemMessage(markRead.error)}
          </p>
        )}
        {inbox.data ? (
          items.length === 0 ? (
            <p className="px-2 py-8 text-center text-small text-ink-subtle">You&apos;re all caught up.</p>
          ) : (
            <ul className="flex flex-col">
              {items.map((item) => (
                <Row
                  key={item.id}
                  item={item}
                  stacked
                  onOpen={() => {
                    if (!item.read) {
                      markRead.mutate({ id: item.id });
                    }
                    onClose();
                  }}
                />
              ))}
              {page === null && inbox.hasNextPage && (
                <li className="flex justify-center pt-2">
                  <Button
                    variant="ghost"
                    busy={inbox.isFetchingNextPage}
                    onClick={() => void inbox.fetchNextPage()}
                    data-testid="show-more"
                  >
                    Show older
                  </Button>
                </li>
              )}
            </ul>
          )
        ) : inbox.isError ? (
          <ErrorState
            error={inbox.error}
            what="your notifications"
            onRetry={() => void inbox.refetch()}
            retrying={inbox.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading your notifications" className="flex flex-col gap-2 p-2">
            {[0, 1, 2, 3].map((key) => (
              <SkeletonLine key={key} size="small" width="w-full" />
            ))}
          </div>
        )}
      </div>
      {page !== null && (
        <div className="flex items-center justify-between border-t border-hairline px-4 py-2 text-small">
          <Link href={page} onClick={onClose} className="text-ink hover:underline">
            See all
          </Link>
          <Link href="/account/" onClick={onClose} className="text-ink-subtle hover:text-ink hover:underline">
            Email settings
          </Link>
        </div>
      )}
    </section>
  );
}
