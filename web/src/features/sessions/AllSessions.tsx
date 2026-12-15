import type { ReactNode } from "react";
import { Link, useSearch } from "wouter";
import { PageTitle } from "@/components/ui/Headers";
import { useSessionPages, useTemplatesKnown } from "@/api/queries";
import { Page } from "@/components/shell/AppShell";
import { Button, buttonClasses } from "@/components/ui/Button";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { cn } from "@/lib/cn";
import { FIT_FRAME } from "@/components/shell/Layout";
import { useWide } from "@/lib/media";
import { useTitle } from "@/lib/title";
import { SessionList, SessionRowsSkeleton, SessionTable } from "./SessionRow";

/**
 * Every session, newest first: the active ones, or the ended ones, a page at a time, as rows with dividers
 * between them. A tab on a laptop; on a phone, reached from Home. The list polls while any session in it can change.
 */
export function AllSessions() {
  useTitle("Sessions");
  const ended = new URLSearchParams(useSearch()).get("show") === "ended";
  const pages = useSessionPages(!ended);
  const namesKnown = useTemplatesKnown();
  const sessions = pages.data?.pages.flatMap((page) => page.sessions);
  const since = staleSince(pages);
  const wide = useWide();
  const Frame = wide ? LaptopFrame : Page;

  return (
    <Frame title="Sessions">
      {since !== null && <StaleNotice updatedAt={since} />}
      <nav aria-label="Which sessions" className="flex gap-2">
        {[
          { label: "Active", href: "/sessions/", current: !ended },
          { label: "Ended", href: "/sessions/?show=ended", current: ended },
        ].map((tab) => (
          <Link
            key={tab.label}
            href={tab.href}
            aria-current={tab.current ? "page" : undefined}
            className={cn(
              "flex min-h-touch items-center rounded-full px-4 text-small font-semibold",
              tab.current
                ? "border border-hairline-tertiary bg-surface-3 text-ink"
                : "border border-hairline text-ink-subtle hover:bg-surface-2",
            )}
          >
            {tab.label}
          </Link>
        ))}
      </nav>
      <section aria-label={ended ? "Ended sessions" : "Active sessions"}>
        {sessions && namesKnown ? (
          sessions.length === 0 ? (
            <EmptyState
              panel
              title={ended ? "No ended sessions" : "Nothing running"}
              action={
                <Link href="/book/" className={buttonClasses("primary", false, true)}>
                  Request a GPU
                </Link>
              }
            >
              {ended
                ? "Sessions that have ended are listed here, with what each one cost."
                : "Sessions finding a GPU or running show here."}
            </EmptyState>
          ) : (
            <div className="flex flex-col gap-4">
              {wide ? <SessionTable sessions={sessions} /> : <SessionList sessions={sessions} />}
              {pages.hasNextPage && (
                <Button
                  variant="ghost"
                  data-testid="show-more"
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
          )
        ) : pages.isError ? (
          <ErrorState
            error={pages.error}
            what="your sessions"
            onRetry={() => void pages.refetch()}
            retrying={pages.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading your sessions" data-testid="loading">
            <SessionRowsSkeleton rows={5} table={wide} />
          </div>
        )}
      </section>
    </Frame>
  );
}

/** From 768 px the list runs the full width of the window, as the other tabs do (web/DESIGN.md "Laptop layout"). */
function LaptopFrame({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className={cn(FIT_FRAME, "flex flex-col gap-6")}>
      <PageTitle>{title}</PageTitle>
      {children}
    </div>
  );
}
