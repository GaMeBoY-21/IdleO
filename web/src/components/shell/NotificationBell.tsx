import { lazy, Suspense, useCallback, useContext, useState } from "react";
import { Bell } from "lucide-react";
import { Link } from "wouter";
import { InboxSourceContext, ownInbox, unreadOf, useInbox } from "@/api/inbox";
import { useCachedMe } from "@/api/queries";
import { useAfterFirstScreen } from "@/lib/after-first-screen";

// The panel and its list are a chunk of their own, asked for only when the bell is pressed (or hovered, to be ready).
const loadPanel = () => import("@/features/notifications/NotificationsPanel");
const NotificationsPanel = lazy(() => loadPanel().then((module) => ({ default: module.NotificationsPanel })));
const Arrivals = lazy(() => import("./Arrivals").then((module) => ({ default: module.Arrivals })));

/** More than this many unread shows as "9+": the badge is a hint, the list is the count. */
const MOST_SHOWN = 9;

/**
 * The bell in the header, the one place a notice shows (ADR 0026): how many are unread, and what's new said once to a
 * screen reader. On a phone it's a link to the list, on a laptop it opens its panel; where a site has no page for the
 * list (the console) it's always the panel. Its box is the same with or without a badge, so the count arriving moves
 * nothing. Until the first screen has loaded it is only the link: no query, no timer, nothing for the screen's first
 * paint to wait behind (ADR 0018); then the count (what the account last said, until the list's own arrives).
 */
export function NotificationBell({ panel = false }: { panel?: boolean }) {
  const { page } = useContext(InboxSourceContext);
  // The console has no first screen to hold back for: a second factor stands in front of it.
  const ready = useAfterFirstScreen() || page === null;
  return ready ? <CountedBell panel={panel || page === null} /> : <BellLink unread={0} />;
}

function CountedBell({ panel }: { panel: boolean }) {
  const inbox = useInbox();
  const own = useContext(InboxSourceContext) === ownInbox;
  const me = useCachedMe();
  const unread = unreadOf(inbox.data) ?? (own ? me?.unreadNotifications : undefined) ?? 0;
  return (
    <>
      {panel ? <BellPanel unread={unread} /> : <BellLink unread={unread} />}
      <Suspense fallback={null}>
        <Arrivals inbox={inbox.data} />
      </Suspense>
    </>
  );
}

/** Its panel opens over the page, as other products' bells do; the page stays where it is. */
function BellPanel({ unread }: { unread: number }) {
  const [open, setOpen] = useState(false);
  const close = useCallback(() => setOpen(false), []);
  return (
    <div className="relative">
      <button
        type="button"
        data-bell
        aria-expanded={open}
        aria-haspopup="true"
        aria-label={unread > 0 ? `Notifications, ${unread} unread` : "Notifications"}
        onClick={() => setOpen((was) => !was)}
        onPointerEnter={() => void loadPanel()}
        className={BELL}
      >
        <BellIcon unread={unread} />
      </button>
      {open && (
        <Suspense fallback={null}>
          <NotificationsPanel onClose={close} />
        </Suspense>
      )}
    </div>
  );
}

const BELL =
  "relative flex size-8 items-center justify-center rounded-control text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch";

function BellIcon({ unread }: { unread: number }) {
  return (
    <>
      <Bell aria-hidden="true" className="size-5" strokeWidth={1.75} />
      {unread > 0 && (
        <span
          aria-hidden="true"
          className="absolute top-0 end-0 flex h-4 min-w-4 items-center justify-center rounded-full bg-ink px-1 text-caption font-medium text-canvas tabular"
        >
          {unread > MOST_SHOWN ? `${MOST_SHOWN}+` : unread}
        </span>
      )}
    </>
  );
}

function BellLink({ unread }: { unread: number }) {
  return (
    <Link
      href="/notifications/"
      aria-label={unread > 0 ? `Notifications, ${unread} unread` : "Notifications"}
      className={BELL}
    >
      <BellIcon unread={unread} />
    </Link>
  );
}
