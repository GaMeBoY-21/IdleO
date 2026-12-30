import { Link } from "wouter";
import { useEarnings, useHosts, type EarningsEntry, type OwnerEarnings } from "@/api/hosting";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import { Page } from "@/components/shell/AppShell";
import { Bars, BarsSkeleton } from "@/components/ui/Bars";
import { Button, buttonClasses } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatMinutes } from "@/lib/hosting";
import { dateFormat, region } from "@/lib/region";
import { useTitle } from "@/lib/title";
import { TakeHome } from "./TakeHome";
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
 * Earnings across every laptop (web/DESIGN.md "Overview"): today, this week, this month and all time, each with the
 * hours rented, and the last 8 weeks in one strip; how busy the GPU was over the last 30 days; then every credit and
 * every lost-time giveback, newest first, a page at a time, as one table, with each laptop's share beside it when there
 * are several. The money is all the ledger's.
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
          <TakeHome costs={owner?.costs} />
          <Busy days={owner?.busy} />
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

/** Earned and rented today, this week, this month and in all, and the last 8 weeks as bars; the same while they load. */
function Totals({ owner }: { owner: OwnerEarnings | undefined }) {
  const periods = [
    { id: "today", label: "Today", paise: owner?.todayPaise, minutes: owner?.rented.today },
    { id: "week", label: "This week", paise: owner?.weekPaise, minutes: owner?.rented.week },
    { id: "month", label: "This month", paise: owner?.monthPaise, minutes: owner?.rented.month },
    { id: "all", label: "All time", paise: owner?.totalPaise, minutes: owner?.rented.all },
  ];
  return (
    <section
      aria-label={owner ? "Totals" : "Loading your earnings"}
      role={owner ? undefined : "status"}
      data-testid="totals"
    >
      <StatGrid>
        {periods.map(({ id, label, paise, minutes }) => (
          <StatTile
            large
            key={id}
            label={label}
            note={minutes === undefined ? "" : `${formatMinutes(minutes)} rented`}
          >
            <span data-testid={`earned-${id}`}>
              {paise === undefined ? waiting : <Money paise={paise} />}
            </span>
          </StatTile>
        ))}
        <StatTile className="figure-wide" label={<span id="weeks-title">The last 8 weeks</span>}>
          <div role="group" aria-labelledby="weeks-title">
            {owner ? <WeeksBars weeks={owner.weeks} /> : <BarsSkeleton count={8} />}
          </div>
        </StatTile>
      </StatGrid>
    </section>
  );
}

const dayAndMonth = dateFormat({ day: "numeric", month: "short", timeZone: "UTC" });

/** How busy the GPU was: the hours rented each day, and how hard it worked in them. */
function Busy({ days }: { days: OwnerEarnings["busy"] | undefined }) {
  return (
    <section aria-labelledby="busy-title" className="flex flex-col gap-2" data-testid="busy">
      <SectionHeader id="busy-title">Rented each day, the last 30 days</SectionHeader>
      {!days ? (
        <BarsSkeleton count={30} />
      ) : days.every((day) => day.rentedMinutes === 0) ? (
        <p className="h-16 text-small text-ink-subtle">Not rented in the last 30 days.</p>
      ) : (
        <Bars
          label="Time rented each day, and how busy the GPU was"
          bars={days.map((day, index) => {
            const name = dayAndMonth(new Date(`${day.date}T00:00:00Z`));
            return {
              key: day.date,
              value: day.rentedMinutes,
              // A date a week, so 30 bars stay readable.
              label: (days.length - 1 - index) % 7 === 0 ? name : "",
              spoken:
                day.gpuPct === null || day.gpuPct === undefined
                  ? `${name}, ${formatMinutes(day.rentedMinutes)} rented`
                  : `${name}, ${formatMinutes(day.rentedMinutes)} rented, the GPU ${day.gpuPct}% busy`,
            };
          })}
        />
      )}
      {/* Holds its line while the figures load, so nothing below moves. */}
      <p className="min-h-4.5 text-caption text-ink-subtle">{days && gpuLine(days)}</p>
    </section>
  );
}

/** The GPU's use across the rented minutes of those days, where the laptop said. */
function gpuLine(days: OwnerEarnings["busy"]): string {
  let minutes = 0;
  let percent = 0;
  for (const day of days) {
    if (day.gpuPct !== null && day.gpuPct !== undefined) {
      minutes += day.rentedMinutes;
      percent += day.rentedMinutes * day.gpuPct;
    }
  }
  return minutes === 0 ? "" : `While rented, the GPU was ${Math.round(percent / minutes)}% busy on average.`;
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
        {entry.electricityPaise !== null && entry.electricityPaise !== undefined && (
          <span className="block text-caption text-ink-subtle">
            About <Money paise={entry.electricityPaise} /> of electricity
          </span>
        )}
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
