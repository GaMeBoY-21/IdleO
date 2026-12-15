import { useState } from "react";
import { count } from "@/lib/format";
import { Link } from "wouter";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import {
  downloadStatement,
  usePayoutHistory,
  usePayoutSummary,
  type PayoutSummary,
  type PayoutView,
} from "@/api/payouts";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, EmptyState, InShape } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { blockedWords, nextPayoutDay, payoutStatus } from "@/lib/payouts";
import { region } from "@/lib/region";
import { formatDateTime, formatDay } from "@/lib/time";
import { HOST_PATHS } from "@/sites/host/paths";
import { usePayoutsLater } from "./payouts-later";

/**
 * A host's payouts on Earnings (ADR 0040): what's pending (each session with the day it becomes available), what's
 * available, when the next payout is, the tax deducted this year, every payout and its status, and the year's
 * statement. Every figure is the server's; asked for after the screen's first paint (`enabled`).
 */
export function PayoutsTile({ enabled }: { enabled: boolean }) {
  const summary = usePayoutSummary(enabled);
  const later = usePayoutsLater();
  if (summary.data) {
    return <Summary summary={summary.data} later={later} />;
  }
  if (summary.isError) {
    // In the space the summary held while loading, so what's under it doesn't jump up.
    return (
      <InShape shape={<SummarySkeleton />}>
        <ErrorState
          error={summary.error}
          what="your payouts"
          onRetry={() => void summary.refetch()}
          retrying={summary.isFetching}
        />
      </InShape>
    );
  }
  return <SummarySkeleton />;
}

export function Summary({
  summary,
  later = false,
}: {
  summary: PayoutSummary;
  /** Payouts stay paused while the country is open with payouts off (ADR 0070): earnings are paid later. */
  later?: boolean;
}) {
  const blocked = blockedWords(summary.blockedBy);
  const nextAvailable = summary.pending.find((session) => session.availableAt != null)?.availableAt;
  return (
    <Tile as="section" aria-labelledby="payouts-title" className="flex flex-col gap-4 xl:p-8">
      <div className="flex items-baseline justify-between gap-2">
        <SectionHeader id="payouts-title">Payouts</SectionHeader>
        <Link href={HOST_PATHS.payoutDetails} className="text-small font-semibold underline">
          Payout details
        </Link>
      </div>
      <StatGrid>
        <StatTile label={<>Available</>}>
          <Money paise={summary.availablePaise} />
        </StatTile>
        <StatTile label={<>Pending</>}>
          <Money paise={summary.pendingPaise} />
        </StatTile>
        <StatTile label={<>Next payout</>}>{later ? "Later" : nextPayoutDay(summary, formatDay)}</StatTile>
        {region().country === "IN" ? (
          <StatTile label={<>Tax deducted {summary.financialYear}</>}>
            <Money paise={summary.yearTdsPaise} />
          </StatTile>
        ) : (
          <StatTile label={<>Paid so far</>}>
            <Money paise={summary.paidPaise} />
          </StatTile>
        )}
      </StatGrid>
      {/* Four lines kept for what's said here, whichever it is and however it wraps on a phone, so nothing below moves. */}
      <div className="flex min-h-20 flex-col gap-1 text-small">
        {blocked ? (
          <p className="font-semibold text-ink">
            {blocked}{" "}
            <Link href={HOST_PATHS.payoutDetails} className="underline">
              Payout details
            </Link>
          </p>
        ) : summary.inFlightPaise > 0 ? (
          <p>
            <Money paise={summary.inFlightPaise} /> is on its way to{" "}
            {region().country === "IN" ? "your UPI ID" : "you"}.
          </p>
        ) : later ? (
          <p className="text-ink-subtle">
            Your earnings are recorded as you earn them, and paid out later: payouts aren&apos;t open yet in
            the pilot.
          </p>
        ) : (
          <p className="text-ink-subtle">
            Paid every Monday from <Money paise={summary.minimumPaise} /> available. Earnings wait 7 days
            after a session, for any report about it.
          </p>
        )}
        {summary.owedPaise > 0 && (
          <p className="text-ink-subtle">
            <Money paise={summary.owedPaise} /> refunded to renters after it was paid out comes out of your
            next earnings.
          </p>
        )}
      </div>
      {summary.pending.length === 0 ? (
        <p className="min-h-touch content-center text-small text-ink-subtle">Nothing pending.</p>
      ) : (
        <details className="text-small">
          <summary className="min-h-touch cursor-pointer content-center font-semibold">
            {summary.pending.length === 1
              ? "1 session pending"
              : `${count(summary.pending.length, "session")} pending`}
            {nextAvailable && <> · the next on {formatDay(nextAvailable)}</>}
          </summary>
          <ul className="flex flex-col divide-y divide-hairline">
            {summary.pending.map((session) => (
              <li key={`${session.hostId}${session.sessionId}`} className="flex items-center gap-2 py-2">
                <span className="min-w-0 flex-1 break-words">
                  {session.machineName}
                  <span className="block text-caption text-ink-subtle">
                    {session.availableAt
                      ? `Available ${formatDay(session.availableAt)}`
                      : "Held while a report about it is open"}
                  </span>
                </span>
                <Money paise={session.amountPaise} className="font-semibold" />
              </li>
            ))}
          </ul>
        </details>
      )}
    </Tile>
  );
}

export function SummarySkeleton() {
  // The year the loaded tile will name, once, for its label.
  const [year] = useState(() => financialYear(Date.now()));
  // The loaded tile's own structure, its figures waiting: the same title row, labels and lines, so the same height.
  return (
    <Tile className="flex flex-col gap-4 xl:p-8" role="status" aria-label="Loading your payouts">
      <div className="flex items-baseline justify-between gap-2">
        <SectionHeader>Payouts</SectionHeader>
      </div>
      <StatGrid>
        {/* The loaded labels, the year's too, so one that wraps on a phone wraps here as well. */}
        {["Available", "Pending", "Next payout", `Tax deducted ${year}`].map((label) => (
          <StatTile key={label} label={label}>
            <SkeletonLine size="card" width="w-2/3" />
          </StatTile>
        ))}
      </StatGrid>
      <div className="flex min-h-20 flex-col gap-1 text-small">
        <SkeletonLine size="small" width="w-2/3" />
      </div>
      <div className="flex min-h-touch items-center">
        <SkeletonLine size="small" width="w-1/3" />
      </div>
    </Tile>
  );
}

/** Every payout, newest first, with its status and, for one that came back, why. */
export function PayoutHistory({ enabled }: { enabled: boolean }) {
  const history = usePayoutHistory(enabled);
  const payouts = history.data?.pages.flatMap((page) => page.payouts);
  return (
    <section aria-labelledby="payout-history-title" className="flex flex-col gap-1">
      <SectionHeader id="payout-history-title">Payout history</SectionHeader>
      {payouts ? (
        payouts.length === 0 ? (
          <EmptyState panel title="No payouts yet">
            Your first payout goes out on a Monday once your earnings are available and your UPI ID is
            checked.
          </EmptyState>
        ) : (
          <div className="flex flex-col gap-4">
            <Tile as="div" className="px-4 py-0">
              <ul className="flex flex-col divide-y divide-hairline">
                {payouts.map((payout) => (
                  <PayoutRow key={payout.id} payout={payout} />
                ))}
              </ul>
            </Tile>
            {history.hasNextPage && (
              <Button
                variant="ghost"
                className="self-center"
                busy={history.isFetchingNextPage}
                onClick={() => void history.fetchNextPage()}
              >
                Show older
              </Button>
            )}
          </div>
        )
      ) : history.isError ? (
        <ErrorState
          error={history.error}
          what="your payouts"
          onRetry={() => void history.refetch()}
          retrying={history.isFetching}
        />
      ) : (
        <Tile as="div" aria-hidden="true" className="flex flex-col divide-y divide-hairline px-4 py-0">
          {[0, 1].map((key) => (
            <div key={key} className="flex min-h-18 items-center gap-2 py-4">
              <div className="flex flex-1 flex-col gap-1">
                <SkeletonLine size="card" width="w-1/2" />
                <SkeletonLine size="small" width="w-1/3" />
              </div>
              <SkeletonLine size="card" width="w-1/4" />
            </div>
          ))}
        </Tile>
      )}
    </section>
  );
}

export function PayoutRow({ payout }: { payout: PayoutView }) {
  const status = payoutStatus(payout.status);
  return (
    <li className="flex min-h-18 items-center gap-2 py-4" data-state={payout.status}>
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <p className="text-button text-ink">
          {formatDay(payout.createdAt)}
          {payout.kind === "final" && " · final"}
        </p>
        <p
          className={cn(
            "text-small",
            status.tone === "danger"
              ? "text-danger"
              : status.tone === "running"
                ? "text-live"
                : "text-ink-subtle",
          )}
        >
          {status.label}
          {payout.processedAt && payout.status === "processed" && ` ${formatDateTime(payout.processedAt)}`}
        </p>
        {/* Two lines at most, the whole reason on hover and focus, so a long one never spills out of its card. */}
        {payout.why && (
          <p className="line-clamp-2 text-small text-ink-subtle" title={payout.why}>
            {payout.why}
          </p>
        )}
        {payout.tdsPaise > 0 && (
          <p className="text-caption text-ink-subtle">
            <Money paise={payout.grossPaise} /> less <Money paise={payout.tdsPaise} /> tax (section{" "}
            {payout.tdsSection})
          </p>
        )}
      </div>
      <p className="shrink-0 self-start text-button text-ink tabular">
        <Money paise={payout.netPaise} />
      </p>
    </li>
  );
}

/**
 * The year's statement: gross paid out, tax deducted, net paid, as PDF or CSV. Drawn whole before the years arrive,
 * its controls waiting, so nothing moves when they do.
 */
export function Statement({ years }: { years: string[] | null }) {
  const [chosen, setChosen] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  // Until the years arrive, this financial year (the first the server lists), so the menu is as wide as it will be.
  const now = useNow("half-minute");
  const year = chosen ?? years?.[0] ?? financialYear(now);
  const download = (format: "pdf" | "csv") => {
    setFailed(false);
    downloadStatement(year, format).catch(() => setFailed(true));
  };
  return (
    <Tile
      as="section"
      aria-labelledby="statement-title"
      aria-busy={years === null}
      className="flex flex-col gap-2"
    >
      <SectionHeader id="statement-title">Yearly statement</SectionHeader>
      <p className="text-small text-ink-subtle">
        What you were paid in a financial year (April to March), the tax deducted and the net: for your tax
        return.
      </p>
      <div className="flex flex-wrap items-end gap-2">
        <label className="flex flex-col gap-2 text-small font-medium">
          Year
          <select
            className="min-h-touch rounded-control bg-surface-2 px-4 text-body"
            value={year}
            disabled={years === null}
            title={years === null ? "Waiting for the years you were paid in." : undefined}
            onChange={(event) => setChosen(event.target.value)}
          >
            {(years ?? [year]).map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </select>
        </label>
        <Button
          variant="ghost"
          disabled={years === null}
          why="Waiting for the years you were paid in."
          data-format="pdf"
          onClick={() => download("pdf")}
        >
          PDF
        </Button>
        <Button
          variant="ghost"
          disabled={years === null}
          why="Waiting for the years you were paid in."
          data-format="csv"
          onClick={() => download("csv")}
        >
          CSV
        </Button>
      </div>
      <p role="alert" className="min-h-4.5 text-caption text-danger">
        {failed ? "We couldn't make the statement. Try again." : ""}
      </p>
    </Tile>
  );
}

/** India's financial year of a moment, `2026-27` from 1 April 2026 to 31 March 2027, as the server names it. */
export function financialYear(at: number): string {
  const india = new Date(at + 5.5 * 3_600_000);
  const start = india.getUTCMonth() >= 3 ? india.getUTCFullYear() : india.getUTCFullYear() - 1;
  return `${start}-${String((start + 1) % 100).padStart(2, "0")}`;
}

/** The statement, with the years the summary names once it has arrived. */
export function StatementTile({ enabled }: { enabled: boolean }) {
  const summary = usePayoutSummary(enabled);
  return <Statement years={summary.data?.statementYears ?? null} />;
}
