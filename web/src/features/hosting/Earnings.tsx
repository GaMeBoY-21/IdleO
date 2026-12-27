import { Link } from "wouter";
import { useEarnings, useHosts, type EarningsEntry, type OwnerEarnings } from "@/api/hosting";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import { Page } from "@/components/shell/AppShell";
import { BarsSkeleton } from "@/components/ui/Bars";
import { Button, buttonClasses } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatMinutes } from "@/lib/hosting";
import { region } from "@/lib/region";
import { useTitle } from "@/lib/title";
import { WeeksBars } from "./WeekBars";
import { usePayoutsLater } from "./payouts-later";
import { HOST_PATHS } from "@/sites/host/paths";

/** When earnings are paid: later, while payouts stay paused for a country open with payouts off (ADR 0070). */
function PayoutNote() {
  const later = usePayoutsLater();
  return (
    <p className="max-w-prose text-small text-ink-subtle">
      {later
        ? "Your earnings are recorded as you earn them, and paid out later: payouts aren't open yet in the pilot."
        : region().country === "IN"
          ? "Paid to your UPI ID every Monday, 7 days after each session."
          : "Paid out every Monday, 7 days after each session."}
    </p>
  );
}

/**
 * Earnings across every laptop (web/DESIGN.md "Overview"): the total, this week, the time rented and the last 8 weeks in
 * one strip, then every credit and every lost-time giveback, newest first, a page at a time, as one table, with each
 * laptop's share beside it when there are several. All of it is the ledger's.
 */
export function Earnings() {
  useTitle("Earnings");
  const hosts = useHosts();
  const live = hosts.data?.hosts.some((host) => host.currentSession != null) ?? false;
  const earnings = useEarnings(live);
  const owner = earnings.data?.pages[0];
  const entries = earnings.data?.pages.flatMap((page) => page.history.entries);
  const since = staleSince(earnings);
  const next = {
    has: earnings.hasNextPage,
    busy: earnings.isFetchingNextPage,
    failed: earnings.isFetchNextPageError,
    load: () => void earnings.fetchNextPage(),
  };
  // Its room is kept while the earnings load, so the table is as wide from the start.
  const several = owner === undefined || owner.machines.length > 1;

  return (
    <Page
      title="Earnings"
      action={
        <Link href={HOST_PATHS.payouts} className={buttonClasses("secondary")}>
          Payouts
        </Link>
      }
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      {earnings.isError && !owner ? (
        <ErrorState
          error={earnings.error}
          what="your earnings"
          onRetry={() => void earnings.refetch()}
          retrying={earnings.isFetching}
        />
      ) : (
        <>
          <div className="flex flex-col gap-2">
            <Totals owner={owner} />
            <PayoutNote />
          </div>
          <div className={cn("grid grid-cols-1 items-start gap-8 xl:gap-10", several && "xl:cols-ended")}>
            <History entries={entries} next={next} />
            {owner && several && <EachLaptop machines={owner.machines} />}
          </div>
        </>
      )}
    </Page>
  );
}

const waiting = <SkeletonLine size="title" width="w-24" />;

/** The totals, this week, the hours rented and the last 8 weeks as bars; the same strip while they load. */
function Totals({ owner }: { owner: OwnerEarnings | undefined }) {
  return (
    <section
      aria-label={owner ? "Totals" : "Loading your earnings"}
      role={owner ? undefined : "status"}
      data-testid="totals"
    >
      <StatGrid>
        <StatTile large label="All laptops, in total" className="basis-1/5">
          {owner ? <Money paise={owner.totalPaise} /> : waiting}
        </StatTile>
        <StatTile large label="This week">
          {owner ? <Money paise={owner.weekPaise} /> : waiting}
        </StatTile>
        <StatTile large label="Rented this week">
          {owner ? formatMinutes(owner.minutesRentedThisWeek) : waiting}
        </StatTile>
        <StatTile className="figure-wide" label={<span id="weeks-title">The last 8 weeks</span>}>
          <div role="group" aria-labelledby="weeks-title">
            {owner ? <WeeksBars weeks={owner.weeks} /> : <BarsSkeleton count={8} />}
          </div>
        </StatTile>
      </StatGrid>
    </section>
  );
}

/** What each laptop has earned in all, one that was removed too. */
function EachLaptop({ machines }: { machines: OwnerEarnings["machines"] }) {
  return (
    <section aria-labelledby="each-title" className="flex flex-col gap-1">
      <SectionHeader id="each-title">Each laptop</SectionHeader>
      <ul
        aria-labelledby="each-title"
        className="flex flex-col divide-y divide-hairline border-y border-hairline"
      >
        {machines.map((machine) => (
          <li
            key={machine.hostId}
            className="flex min-h-9 items-center justify-between gap-4 py-1 text-small pointer-coarse:min-h-touch"
          >
            <span className="min-w-0 break-words text-ink">
              {machine.name}
              {machine.removed && <span className="text-ink-subtle"> (removed)</span>}
            </span>
            <Money paise={machine.earnedPaise} className="font-medium" />
          </li>
        ))}
      </ul>
    </section>
  );
}

const COLUMNS: readonly Column[] = [
  { label: "What" },
  { label: "Laptop", width: "w-1/4", wide: true },
  { label: "Time", width: "w-20", wide: true, numeric: true },
  { label: "When", width: "w-28", wide: true, numeric: true },
  { label: "Amount", width: "w-20", numeric: true },
];

/** Every credit and giveback, newest first, a page at a time. */
function History({
  entries,
  next,
}: {
  entries: EarningsEntry[] | undefined;
  next: { has: boolean; busy: boolean; failed: boolean; load: () => void };
}) {
  return (
    <section aria-labelledby="history-title" className="flex min-w-0 flex-col gap-1">
      <SectionHeader id="history-title">History</SectionHeader>
      {entries?.length === 0 ? (
        <EmptyState panel title="Nothing earned yet">
          Earnings show here.
        </EmptyState>
      ) : (
        <DataTable fixed caption="Every credit and giveback" columns={COLUMNS}>
          {entries
            ? entries.map((entry) => <EntryRow key={entry.id} entry={entry} />)
            : [0, 1, 2, 3].map((key) => (
                <DataRow key={key} aria-hidden="true">
                  <DataCell>
                    <SkeletonLine size="small" width="w-40" />
                  </DataCell>
                  <DataCell className="hidden md:table-cell" />
                  <DataCell className="hidden md:table-cell" />
                  <DataCell className="hidden md:table-cell" />
                  <DataCell>
                    <SkeletonLine size="small" width="w-20" />
                  </DataCell>
                </DataRow>
              ))}
        </DataTable>
      )}
      {next.has && (
        <Button variant="secondary" className="mt-4 self-center" busy={next.busy} onClick={next.load}>
          Show older
        </Button>
      )}
      {next.failed && (
        <p className="text-small text-danger" role="alert">
          We couldn&apos;t load older entries. Try again.
        </p>
      )}
    </section>
  );
}

/** One credit or giveback: what it was for and for how long, the laptop and when, and the amount. */
function EntryRow({ entry }: { entry: EarningsEntry }) {
  const givenBack = entry.amountPaise < 0;
  const minutes = !givenBack && entry.minutes > 0 ? formatMinutes(entry.minutes) : null;
  return (
    <DataRow data-kind={entry.kind} data-held={entry.payoutHeld || undefined}>
      <DataCell>
        <span className="font-medium break-words text-ink">{entry.label}</span>
        <span className="block text-caption text-ink-subtle md:hidden">
          {entry.machineName}
          {minutes && ` · ${minutes}`} · <RelativeTime value={entry.createdAt} />
        </span>
        {entry.kind === "recovered_after_payout" && (
          <span className="block text-caption text-ink-subtle">
            Taken from your unpaid earnings, never from your bank account
          </span>
        )}
        {entry.payoutHeld && (
          <span className="block text-caption font-medium text-ink">
            Held from payout while a report is open
          </span>
        )}
      </DataCell>
      <DataCell className="hidden text-ink-subtle md:table-cell">{entry.machineName}</DataCell>
      <DataCell numeric className="hidden text-ink-subtle md:table-cell">
        {minutes ?? "—"}
      </DataCell>
      <DataCell numeric className="hidden text-ink-subtle md:table-cell">
        <RelativeTime value={entry.createdAt} />
      </DataCell>
      <DataCell numeric className={"font-medium text-ink"}>
        <span className="sr-only">{givenBack ? "Taken back" : "Earned"} </span>
        <span aria-hidden="true">{givenBack ? "−" : "+"}</span>
        <Money paise={Math.abs(entry.amountPaise)} />
      </DataCell>
    </DataRow>
  );
}
