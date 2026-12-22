import { ArrowDown } from "lucide-react";
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import type { ThreadMessage } from "@/api/messages";
import { Button } from "@/components/ui/Button";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { dayHeading } from "@/lib/days";
import { Bubble, Words, type MessageActions } from "./Bubble";
import type { Pending } from "./Composer";
import { lineNote, onArrival, timeline } from "./rules";
import { Ticks } from "./Tick";

/** Within this of the end counts as at the foot: a new message then carries the view with it. */
const FOOT_PX = 80;

/** What scrolls: the pane itself on a laptop, the page on a phone or a narrow window. */
function scrollerOf(pane: HTMLElement): HTMLElement {
  return pane.scrollHeight > pane.clientHeight + 1 && getComputedStyle(pane).overflowY !== "visible"
    ? pane
    : ((document.scrollingElement ?? document.documentElement) as HTMLElement);
}

const fromFoot = (box: HTMLElement) =>
  box.scrollHeight -
  box.scrollTop -
  (box === document.scrollingElement ? window.innerHeight : box.clientHeight);

/**
 * A conversation's messages, oldest first (ADR 0082): a line at each day and one where the unread ones start; older
 * ones load as the person scrolls up, without moving what they're reading; someone at the foot follows a new message,
 * and someone reading older ones is told how many arrived. It says which of the other side's messages are on screen
 * now, which is what "seen" means.
 */
export function MessageList({
  lines,
  pending,
  onRetry,
  actions,
  other,
  unreadAfter,
  older,
  target,
  onInView,
  empty,
}: {
  lines: ThreadMessage[];
  pending: Pending[];
  onRetry: (outgoing: Pending) => void;
  actions: MessageActions;
  other: string;
  /** How far the person had read when this opened, where it had unread ones; undefined where it had none. */
  unreadAfter: string | null | undefined;
  older: { has: boolean; loading: boolean; load: () => void };
  /** A message to bring into view: a quote's original, or a search result. */
  target: { id: string } | null;
  /** The newest of their messages now on screen, or null. */
  onInView: (newest: string | null) => void;
  /** What shows while there's nothing yet. */
  empty: ReactNode;
}) {
  const pane = useRef<HTMLDivElement>(null);
  const top = useRef<HTMLDivElement>(null);
  const end = useRef<HTMLDivElement>(null);
  const atFoot = useRef(true);
  const seen = useRef<{ newest: string | null; oldest: string | null; pending: number } | null>(null);
  const before = useRef<{ height: number; top: number } | null>(null);
  const [missed, setMissed] = useState(0);
  const [highlighted, setHighlighted] = useState<string | null>(null);
  const now = useNow("half-minute");
  const items = timeline(lines, unreadAfter);
  const newest = lines.at(-1)?.id ?? null;
  const oldest = lines[0]?.id ?? null;

  const toFoot = useCallback(() => {
    const box = pane.current;
    if (!box) {
      return;
    }
    if (scrollerOf(box) === box) {
      box.scrollTop = box.scrollHeight;
    } else {
      end.current?.scrollIntoView({ block: "end" });
    }
    setMissed(0);
  }, []);

  // Where the view goes as messages come: to the unread line on opening, along with the foot for someone there or
  // for their own, and nowhere for someone reading older ones.
  useLayoutEffect(() => {
    const box = pane.current;
    if (!box || newest === null) {
      return;
    }
    const last = seen.current;
    seen.current = { newest, oldest, pending: pending.length };
    if (!last) {
      const mark = box.querySelector("[data-new]");
      if (mark) {
        mark.scrollIntoView({ block: "start" });
      } else {
        toFoot();
      }
      return;
    }
    if (oldest !== last.oldest && before.current) {
      const scroller = scrollerOf(box);
      scroller.scrollTop = before.current.top + (scroller.scrollHeight - before.current.height);
      before.current = null;
    }
    const added = lines.filter((line) => line.id > (last.newest ?? ""));
    const sending = pending.length > last.pending;
    if (added.length === 0 && !sending) {
      return;
    }
    const next = onArrival({
      atFoot: atFoot.current,
      theirs: added.filter((line) => !line.mine && line.kind === "text").length,
      own: sending || added.some((line) => line.mine),
      missed,
    });
    if (next.follow) {
      toFoot();
    } else {
      setMissed(next.missed);
    }
    // What has arrived is what this is about: the count it adds to is read as it stands.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [newest, oldest, pending.length, toFoot]);

  useEffect(() => {
    const look = () => {
      const box = pane.current;
      if (box) {
        atFoot.current = fromFoot(scrollerOf(box)) < FOOT_PX;
        if (atFoot.current) {
          setMissed(0);
        }
      }
    };
    const box = pane.current;
    box?.addEventListener("scroll", look, { passive: true });
    window.addEventListener("scroll", look, { passive: true });
    return () => {
      box?.removeEventListener("scroll", look);
      window.removeEventListener("scroll", look);
    };
  }, []);

  const { has, loading, load } = older;
  const loadOlder = useCallback(() => {
    const box = pane.current;
    if (box) {
      const scroller = scrollerOf(box);
      before.current = { height: scroller.scrollHeight, top: scroller.scrollTop };
      load();
    }
  }, [load]);

  // Reaching the top loads the older ones; the button is there for a keyboard and a screen reader.
  useEffect(() => {
    const mark = top.current;
    if (!mark || !has || loading || typeof IntersectionObserver === "undefined") {
      return undefined;
    }
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting) && seen.current) {
        loadOlder();
      }
    });
    observer.observe(mark);
    return () => observer.disconnect();
  }, [has, loading, loadOlder]);

  // Which of theirs are on screen: the end of each is watched, so a long one counts once it's been scrolled through.
  const report = useRef(onInView);
  useEffect(() => {
    report.current = onInView;
  }, [onInView]);
  useEffect(() => {
    const box = pane.current;
    if (!box || typeof IntersectionObserver === "undefined") {
      return undefined;
    }
    const inView = new Set<string>();
    const observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        const id = (entry.target as HTMLElement).dataset.end ?? "";
        if (entry.isIntersecting) {
          inView.add(id);
        } else {
          inView.delete(id);
        }
      }
      report.current([...inView].sort().at(-1) ?? null);
    });
    box.querySelectorAll("[data-end]").forEach((mark) => observer.observe(mark));
    return () => observer.disconnect();
  }, [newest, oldest]);

  // Bring a chosen message into view, loading back to it if it's older than what's here.
  const sought = useRef<{ id: string } | null>(null);
  useEffect(() => {
    if (!target || sought.current === target) {
      return undefined;
    }
    const found = pane.current?.querySelector(`[data-message="${CSS.escape(target.id)}"]`);
    if (!found) {
      if (has && !loading && (oldest === null || target.id < oldest)) {
        loadOlder();
      }
      return undefined;
    }
    sought.current = target;
    found.scrollIntoView({ block: "center" });
    setHighlighted(target.id);
    const timer = window.setTimeout(() => setHighlighted(null), 2000);
    return () => window.clearTimeout(timer);
  }, [target, has, loading, oldest, loadOlder]);

  return (
    <div className="relative flex min-h-0 flex-1 flex-col">
      <div ref={pane} className="flex min-h-0 flex-1 flex-col overflow-y-auto px-4 pb-2">
        <div ref={top} />
        {has && (
          <div className="flex justify-center py-2">
            <Button variant="ghost" busy={loading} onClick={loadOlder}>
              Show older messages
            </Button>
          </div>
        )}
        {lines.length === 0 && pending.length === 0 ? (
          empty
        ) : (
          <ol className="mt-auto flex flex-col" aria-live="polite" aria-relevant="additions">
            {items.map((item) =>
              item.kind === "day" ? (
                <li key={item.key} className="flex justify-center pt-4 pb-1">
                  <span className="text-caption font-medium text-ink-subtle">{dayHeading(item.at, now)}</span>
                </li>
              ) : item.kind === "new" ? (
                <li
                  key={item.key}
                  data-new
                  data-testid="new-messages"
                  className="mt-4 flex items-center gap-2 text-caption font-medium text-ink"
                >
                  <span aria-hidden="true" className="h-px flex-1 bg-hairline-strong" />
                  New messages
                  <span aria-hidden="true" className="h-px flex-1 bg-hairline-strong" />
                </li>
              ) : item.line.kind === "renamed" || (item.line.kind === "erased" && !item.line.deleted) ? (
                <Note key={item.key} line={item.line} />
              ) : (
                <Bubble
                  key={item.key}
                  line={item.line}
                  other={other}
                  now={now}
                  first={item.first}
                  last={item.last}
                  highlighted={highlighted === item.line.id}
                  actions={actions}
                />
              ),
            )}
            {pending.map((outgoing) => (
              <PendingLine key={outgoing.key} outgoing={outgoing} onRetry={() => onRetry(outgoing)} />
            ))}
          </ol>
        )}
        <div ref={end} />
      </div>
      {missed > 0 && (
        <div className="pointer-events-none sticky bottom-2 z-raised flex h-0 items-end justify-center">
          <Button
            variant="secondary"
            data-testid="jump-new"
            onClick={toFoot}
            className="pointer-events-auto absolute bottom-2 shadow-menu"
          >
            <ArrowDown aria-hidden="true" className="size-4" strokeWidth={2} />
            {missed} new
          </Button>
        </div>
      )}
    </div>
  );
}

/** A line that isn't a message: a rename, or a message gone with its account. */
function Note({ line }: { line: ThreadMessage }) {
  return (
    <li data-message={line.id} className="py-2 text-center text-caption text-ink-subtle">
      {lineNote(line)}
    </li>
  );
}

function PendingLine({ outgoing, onRetry }: { outgoing: Pending; onRetry: () => void }) {
  return (
    <li data-testid="pending" data-state={outgoing.state} className="mt-1 flex flex-col items-end gap-1">
      <div
        className={cn(
          "flex max-w-prose flex-col gap-1 rounded-card px-4 py-2",
          outgoing.state === "failed" ? "border border-danger bg-canvas" : "bg-surface-3",
        )}
      >
        <Words body={outgoing.body} />
        {outgoing.state === "sending" && <Ticks state="sending" className="self-end text-ink-subtle" />}
      </div>
      {outgoing.state === "failed" && (
        <span className="flex items-center gap-2 text-caption text-danger">
          Not sent.
          <Button variant="ghost" onClick={onRetry}>
            Retry
          </Button>
        </span>
      )}
    </li>
  );
}
