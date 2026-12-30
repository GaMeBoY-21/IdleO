import { AlertTriangle, RefreshCw } from "lucide-react";
import type { ReactNode } from "react";
import { Link } from "wouter";
import { ApiError } from "@/api/errors";
import { Button } from "./Button";
import { Hint } from "./Hint";
import { RelativeTime } from "./Time";

/**
 * The empty state (web/DESIGN.md "States"): one short line and the one thing to do about it. Anything more it would say
 * is behind a "?" beside the line, never on the page.
 */
export function EmptyState({
  title,
  children,
  action,
  panel = false,
}: {
  title: string;
  children?: ReactNode;
  action?: ReactNode;
  /** A whole list with nothing in it: a row in the list's own frame, its line said out loud, its action at the end. */
  panel?: boolean;
}) {
  if (panel) {
    return (
      <div
        className="flex flex-wrap items-center justify-between gap-4 border-y border-hairline py-4"
        data-testid="empty"
      >
        <p className="flex min-w-0 flex-wrap items-baseline gap-x-2 text-body">
          <span className="font-medium">{title}</span>
          {children && <span className="text-small text-ink-subtle">{children}</span>}
        </p>
        {action}
      </div>
    );
  }
  return (
    <div className="flex flex-col items-start gap-2 py-2" data-testid="empty">
      <div className="flex items-center gap-1">
        <p className="text-body font-medium">{title}</p>
        {children && <Hint about={title}>{children}</Hint>}
      </div>
      {action}
    </div>
  );
}

/**
 * What replaces a loading shape (an error, a short empty state) drawn in the space that shape held, so it doesn't pull
 * up what's below it: the shape stays, unseen and unread, and the content sits over it.
 */
export function InShape({ shape, children }: { shape: ReactNode; children: ReactNode }) {
  return (
    <div className="grid grid-cols-1">
      <div aria-hidden="true" className="invisible col-start-1 row-start-1">
        {shape}
      </div>
      <div className="col-start-1 row-start-1 flex flex-col justify-center">{children}</div>
    </div>
  );
}

/** What went wrong, in one sentence, beside the button that tries again. Never a raw status code. */
export function errorSentence(error: unknown, what: string): string {
  if (error instanceof ApiError && error.status === 404) {
    return `We couldn't find ${what}. Check the link.`;
  }
  if (error instanceof ApiError && error.status >= 500) {
    return `We couldn't load ${what}: something went wrong on our side.`;
  }
  return `We couldn't load ${what}. Check your connection.`;
}

export function ErrorState({
  error,
  what,
  onRetry,
  retrying,
  unreportable = false,
}: {
  error: unknown;
  what: string;
  onRetry: () => void;
  retrying?: boolean;
  /** Where there's no Help screen to report it on: the admin console. */
  unreportable?: boolean;
}) {
  return (
    <div className="flex flex-col items-start gap-2 py-2" data-testid="error">
      <p className="flex max-w-prose gap-2 text-small">
        <AlertTriangle aria-hidden="true" className="mt-px size-4 shrink-0 text-warning" strokeWidth={1.75} />
        {errorSentence(error, what)}
      </p>
      <div className="flex items-center gap-4">
        <Button variant="ghost" className="btn-start" onClick={onRetry} busy={retrying ?? false}>
          {!retrying && <RefreshCw aria-hidden="true" className="size-4" strokeWidth={1.75} />}
          Try again
        </Button>
        {!unreportable && (
          <Link href={`/account/help/?bug=${location.pathname}`} className="link-target text-small underline">
            Report this
          </Link>
        )}
      </div>
    </div>
  );
}

/**
 * When a screen's figures went stale: the oldest of its queries whose last refresh failed, or null while every one
 * is current. A screen shows one stale notice, at its top, from this (web/DESIGN.md "States").
 */
export function staleSince(
  ...queries: { data?: unknown; isRefetchError: boolean; dataUpdatedAt: number }[]
): number | null {
  const stale = queries.filter((query) => query.data !== undefined && query.isRefetchError);
  return stale.length === 0 ? null : Math.min(...stale.map((query) => query.dataUpdatedAt));
}

/**
 * The partial state, one quiet line: the figures shown are from an earlier refresh, and the app is retrying. `stream`:
 * a live view's stream dropped, and the figures are read every few seconds until it's back.
 */
export function StaleNotice({ updatedAt, stream = false }: { updatedAt: number; stream?: boolean }) {
  return (
    <p role="status" data-testid="stale" className="flex items-center gap-2 text-small text-ink-subtle">
      <AlertTriangle aria-hidden="true" className="size-4 shrink-0 text-warning" strokeWidth={1.75} />
      <span>
        {stream ? "Live updates stopped" : "Couldn't refresh"} · updated{" "}
        <RelativeTime value={new Date(updatedAt).toISOString()} /> · {stream ? "reconnecting…" : "retrying…"}
      </span>
    </p>
  );
}
