import { say } from "virtual:words";
import type { ReactNode } from "react";
import type { UseQueryResult } from "@tanstack/react-query";
import type { Wallet } from "@/api/queries";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, InShape } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { formatDay, formatTime } from "@/lib/time";

/** Figures updated before this were restored from an earlier visit (src/api/persisted-cache.ts). */
const PAGE_OPENED_AT = Date.now();

/**
 * The renter's credit, one card across the page (web/DESIGN.md "Credit"): what they can spend now, big, and under it on one
 * muted line what's on hold, bought and free (ADR 0039) when that says more than the figure, then when free credit runs
 * out; beside it, `add`: Add credit with its amounts, or the pilot's free credit. A stale refresh is said once, at the top
 * of the screen (staleSince), not here.
 */
export function CreditCard({ wallet, add }: { wallet: UseQueryResult<Wallet>; add?: ReactNode }) {
  // Figures kept from an earlier visit say when they're from until the fresh ones arrive.
  const restored =
    wallet.data && wallet.isFetching && !wallet.isRefetchError && wallet.dataUpdatedAt < PAGE_OPENED_AT;
  return (
    <Tile
      tone="raised"
      size="lg"
      aria-labelledby="credit-title"
      className={cn("grid grid-cols-1 gap-8", add !== undefined && "md:grid-cols-2 md:gap-12")}
    >
      <h2 id="credit-title" className="sr-only">
        Your credit
      </h2>
      {/* At the top, so it stays put as what's beside it settles on its height. */}
      <div className="flex flex-col">
        {wallet.data ? (
          <>
            <div className="flex flex-col gap-1">
              <p className="text-small font-medium text-ink-subtle">Available</p>
              <p className="text-timer xl:text-timer-lg" data-testid="available">
                <Money paise={wallet.data.availablePaise} />
              </p>
              {/* What's on hold, bought and free, on one line: only the parts that aren't zero. */}
              <p className="min-h-5 text-small text-ink-muted tabular">
                {breakdown(wallet.data).map((part, index) => (
                  <span key={part.kind} data-testid={part.kind}>
                    {index > 0 && " · "}
                    <Money paise={part.paise} /> {part.what}
                  </span>
                ))}
              </p>
              <p className="min-h-4.5 text-caption text-ink-subtle" role="status">
                {restored ? (
                  <>
                    Updated <span className="tabular">{formatTime(wallet.dataUpdatedAt)}</span> · refreshing
                  </>
                ) : (
                  freeNote(wallet.data)
                )}
              </p>
            </div>
          </>
        ) : wallet.isError ? (
          <InShape shape={<CreditSkeleton />}>
            <ErrorState
              error={wallet.error}
              what="your credit"
              onRetry={() => void wallet.refetch()}
              retrying={wallet.isFetching}
            />
          </InShape>
        ) : (
          <CreditSkeleton />
        )}
      </div>
      {add !== undefined && <div className="flex flex-col border-hairline md:border-s md:ps-12">{add}</div>}
    </Tile>
  );
}

/** When the free credit runs out: the soonest expiry, or that it doesn't; free credit is always spent first. */
function freeNote(wallet: Wallet): string {
  if (wallet.freePaise === 0) {
    return "";
  }
  return wallet.freeExpiresAt
    ? `Free credit is spent first; some expires ${formatDay(wallet.freeExpiresAt)}.`
    : "Free credit is spent first, and never expires.";
}

/**
 * The parts of the balance worth naming, in the order a renter reads them: none when the one part there is is the figure
 * itself ("₹462.12 free" under ₹462.12 says nothing).
 */
function breakdown(wallet: Wallet): { kind: string; paise: number; what: string }[] {
  const parts = [
    { kind: "on-hold", paise: wallet.reservedPaise, what: say("on hold") },
    { kind: "bought", paise: wallet.boughtPaise, what: say("bought") },
    { kind: "free", paise: wallet.freePaise, what: say("free") },
  ].filter((part) => part.paise > 0);
  return parts.length === 1 && parts[0]!.paise === wallet.availablePaise ? [] : parts;
}

/** Exactly the loaded figures' shape, line for line, so nothing below them moves when they arrive. */
function CreditSkeleton() {
  return (
    <div className="flex flex-col gap-4" role="status" aria-label="Loading your credit">
      <div className="flex flex-col gap-1">
        <SkeletonLine size="small" width="w-1/4" />
        {/* The big figure's line: text-timer, and text-timer-lg from 1200 px, as the figure itself. */}
        <div aria-hidden="true" className="flex h-14 items-center xl:h-15">
          <div className="skeleton h-12 w-1/2 rounded-control" />
        </div>
        <SkeletonLine size="small" width="w-2/3" />
        <SkeletonLine size="caption" width="w-1/3" />
      </div>
    </div>
  );
}
