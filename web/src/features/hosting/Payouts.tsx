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
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, EmptyState, InShape } from "@/components/ui/States";
import { Select } from "@/components/ui/Inputs";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { blockedWords, nextPayoutDay, payoutStatus } from "@/lib/payouts";
import { dateFormat, region } from "@/lib/region";
import { formatDateTime, formatDay } from "@/lib/time";
import { HOST_PATHS } from "@/sites/host/paths";
import { usePayoutsLater } from "./payouts-later";

/**
 * A host's payouts (ADR 0040): what's pending (each session with the day it becomes available), what's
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
    <section aria-labelledby="payouts-title" className="flex flex-col gap-2">
      <h2 id="payouts-title" className="sr-only">
        Balance
      </h2>
      <StatGrid>
        <StatTile large label="Available">
          <Money paise={summary.availablePaise} />
        </StatTile>
        <StatTile large label="Pending">
          <Money paise={summary.pendingPaise} />
        </StatTile>
        <StatTile large label="Next payout">
          {later ? "Later" : nextPayoutDay(summary, formatDay)}
        </StatTile>
        {region().country === "IN" ? (
          <StatTile large label={`Tax deducted ${summary.financialYear}`}>
            <Money paise={summary.yearTdsPaise} />
          </StatTile>
        ) : (
          <StatTile large label="Paid so far">
            <Money paise={summary.paidPaise} />
          </StatTile>
        )}
      </StatGrid>
      {/* Room for what's said here, whichever it is and however it wraps on a phone, so nothing below moves. */}
      <div className="flex min-h-10 flex-col gap-1 text-small">
        {blocked ? (
          <p className="font-medium text-ink">
            {blocked}{" "}
            <Link href={HOST_PATHS.payoutDetails} className="underline underline-offset-4">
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
        <p className={cn(PENDING, "text-ink-subtle")}>Nothing pending.</p>
      ) : (
        <details className="border-y border-hairline text-small">
          <summary className={cn(PENDING, "cursor-pointer font-medium")}>
            {summary.pending.length === 1
              ? "1 session pending"
              : `${count(summary.pending.length, "session")} pending`}
            {nextAvailable && <> · the next on {formatDay(nextAvailable)}</>}
          </summary>
          <ul className="flex flex-col divide-y divide-hairline border-t border-hairline">
            {summary.pending.map((session) => (
              <li
                key={`${session.hostId}${session.sessionId}`}
                className="flex min-h-9 items-center gap-4 py-1 pointer-coarse:min-h-touch"
              >
                <span className="min-w-0 flex-1 break-words">{session.machineName}</span>
                <span className="text-ink-subtle">
                  {session.availableAt
                    ? `Available ${formatDay(session.availableAt)}`
                    : "Held while a report about it is open"}
                </span>
                <Money paise={session.amountPaise} className="w-24 text-end font-medium" />
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  );
}

/** The pending sessions' one line, there or not. */
const PENDING = "min-h-touch content-center text-small";

export function SummarySkeleton() {
  // The year the loaded strip will name, once, for its label.
  const [year] = useState(() => financialYear(Date.now()));
  // The loaded strip's own structure, its figures waiting: the same labels and lines, so the same height.
  return (
    <div className="flex flex-col gap-2" role="status" aria-label="Loading your payouts">
      <StatGrid>
        {/* The loaded labels, the year's too, so one that wraps on a phone wraps here as well. */}
        {["Available", "Pending", "Next payout", `Tax deducted ${year}`].map((label) => (
          <StatTile large key={label} label={label}>
            <SkeletonLine size="title" width="w-24" />
          </StatTile>
        ))}
      </StatGrid>
      <div className="flex min-h-10 flex-col gap-1 text-small">
        <SkeletonLine size="small" width="w-1/2" />
      </div>
      <div className="flex min-h-touch items-center">
        <SkeletonLine size="small" width="w-1/4" />
      </div>
    </div>
  );
}

const COLUMNS: readonly Column[] = [
  { label: "Date", width: "w-28 md:w-1/4" },
  { label: "Status" },
  { label: "Amount", numeric: true, width: "w-20 md:w-28" },
];

/** Every payout, newest first, with its status and, for one that came back, why. */
export function PayoutHistory({ enabled }: { enabled: boolean }) {
  const history = usePayoutHistory(enabled);
  const payouts = history.data?.pages.flatMap((page) => page.payouts);
  return (
    <section aria-labelledby="payout-history-title" className="flex min-w-0 flex-col gap-1">
      <SectionHeader id="payout-history-title">Payout history</SectionHeader>
      {payouts?.length === 0 ? (
        <EmptyState panel title="No payouts yet">
          Your first payout goes out on a Monday once your earnings are available and your UPI ID is checked.
        </EmptyState>
      ) : history.isError && !payouts ? (
        <ErrorState
          error={history.error}
          what="your payouts"
          onRetry={() => void history.refetch()}
          retrying={history.isFetching}
        />
      ) : (
        <DataTable fixed caption="Every payout" columns={COLUMNS}>
          {payouts
            ? payouts.map((payout) => <PayoutRow key={payout.id} payout={payout} />)
            : [0, 1].map((key) => (
                <DataRow key={key} aria-hidden="true">
                  <DataCell>
                    <SkeletonLine size="small" width="w-20" />
                  </DataCell>
                  <DataCell>
                    <SkeletonLine size="small" width="w-32" />
                  </DataCell>
                  <DataCell>
                    <SkeletonLine size="small" width="w-20" />
                  </DataCell>
                </DataRow>
              ))}
        </DataTable>
      )}
      {history.hasNextPage && (
        <Button
          variant="secondary"
          className="mt-4 self-center"
          busy={history.isFetchingNextPage}
          onClick={() => void history.fetchNextPage()}
        >
          Show older
        </Button>
      )}
    </section>
  );
}

export function PayoutRow({ payout }: { payout: PayoutView }) {
  const status = payoutStatus(payout.status);
  return (
    <DataRow data-state={payout.status}>
      <DataCell className="align-top text-ink">
        {formatDay(payout.createdAt)}
        {payout.kind === "final" && " · final"}
      </DataCell>
      <DataCell className="align-top">
        <span
          className={cn(
            status.tone === "danger"
              ? "text-danger"
              : status.tone === "running"
                ? "text-ink"
                : "text-ink-subtle",
          )}
        >
          {status.label}
        </span>
        {payout.processedAt && payout.status === "processed" && (
          <span className="text-ink-subtle"> {formatDateTime(payout.processedAt)}</span>
        )}
        {/* The whole of it: what went wrong with someone's money is never cut short. */}
        {payout.why && <span className="block text-caption text-ink-subtle">{payout.why}</span>}
        {payout.tdsPaise > 0 && (
          <span className="block text-caption text-ink-subtle">
            <Money paise={payout.grossPaise} /> less <Money paise={payout.tdsPaise} /> tax (section{" "}
            {payout.tdsSection})
          </span>
        )}
      </DataCell>
      <DataCell numeric className="align-top font-medium text-ink">
        <Money paise={payout.netPaise} />
      </DataCell>
    </DataRow>
  );
}

const monthName = dateFormat({ month: "long", year: "numeric", timeZone: "UTC" });

/**
 * A year's or a month's statement: gross paid out, tax deducted, net paid, as PDF or CSV. Drawn whole before they arrive,
 * its controls waiting, so nothing moves when they do.
 */
export function Statement({ years, months }: { years: string[] | null; months: string[] }) {
  const [chosen, setChosen] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  // Until the years arrive, this financial year (the first the server lists), so the menu is as wide as it will be.
  const now = useNow("half-minute");
  const year = years?.[0] ?? financialYear(now);
  // A year and a month can be written alike ("2026-12"), so each choice says which it is.
  const period = chosen ?? `year:${year}`;
  const download = (format: "pdf" | "csv") => {
    const [kind, name = year] = period.split(":");
    setFailed(false);
    downloadStatement(kind === "month" ? { month: name } : { year: name }, format).catch(() =>
      setFailed(true),
    );
  };
  return (
    <section aria-labelledby="statement-title" aria-busy={years === null} className="flex flex-col gap-2">
      <SectionHeader id="statement-title">Statement</SectionHeader>
      <p className="text-small text-ink-subtle">
        What you were paid in a financial year (April to March) or a month, the tax deducted and the net.
      </p>
      <div className="flex flex-wrap items-end gap-2">
        <Select
          label="Period"
          name="period"
          className="flex-1"
          value={period}
          disabled={years === null}
          title={years === null ? "Waiting for the years you were paid in." : undefined}
          onChange={(event) => setChosen(event.target.value)}
        >
          <optgroup label="Financial year">
            {(years ?? [year]).map((option) => (
              <option key={option} value={`year:${option}`}>
                {option}
              </option>
            ))}
          </optgroup>
          <optgroup label="Month">
            {months.map((month) => (
              <option key={month} value={`month:${month}`}>
                {monthName(new Date(`${month}-01T00:00:00Z`))}
              </option>
            ))}
          </optgroup>
        </Select>
        <Button
          variant="secondary"
          disabled={years === null}
          why="Waiting for the years you were paid in."
          data-format="pdf"
          onClick={() => download("pdf")}
        >
          PDF
        </Button>
        <Button
          variant="secondary"
          disabled={years === null}
          why="Waiting for the years you were paid in."
          data-format="csv"
          onClick={() => download("csv")}
        >
          CSV
        </Button>
      </div>
      <p role="alert" className="text-caption text-danger empty:hidden">
        {failed ? "We couldn't make the statement. Try again." : ""}
      </p>
    </section>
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
  return (
    <Statement years={summary.data?.statementYears ?? null} months={summary.data?.statementMonths ?? []} />
  );
}
