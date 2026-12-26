import type { InboxItem } from "@/api/inbox";
import { AppLink } from "@/components/ui/AppLink";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";

/** A row is as tall whatever its words (its body always has room for two lines), so the list is its skeleton's height. */
export const ROW = "flex items-start gap-4 px-2 py-2 xl:items-center";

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
