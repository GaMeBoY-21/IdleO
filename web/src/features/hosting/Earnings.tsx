import { Link } from "wouter";
import { useEarnings, useHosts, type EarningsEntry, type OwnerEarnings } from "@/api/hosting";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { PageTitle, SectionHeader } from "@/components/ui/Headers";
import { Page } from "@/components/shell/AppShell";
import { FIT_FRAME } from "@/components/shell/Layout";
import { Button } from "@/components/ui/Button";
import { Tile } from "@/components/ui/Tile";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatMinutes } from "@/lib/hosting";
import { useWide } from "@/lib/media";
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

const ROW = "flex min-h-18 items-center gap-2 py-4";

/**
 * Earnings across every machine (docs/design/hosting/earnings-phone.html): the total, this week and the time rented,
 * then every credit and every lost-time giveback, newest first, a page at a time. All of it is the ledger's. Below
 * them, the payouts (ADR 0040): what's pending and available, the next payday, every payout and the year's statement,
 * asked for after the first paint.
 */
export function Earnings() {
  useTitle("Earnings");
  const hosts = useHosts();
  const live = hosts.data?.hosts.some((host) => host.currentSession != null) ?? false;
  const earnings = useEarnings(live);
  const owner = earnings.data?.pages[0];
  const entries = earnings.data?.pages.flatMap((page) => page.history.entries);
  const since = staleSince(earnings);
  const wide = useWide();
  const next = {
    has: earnings.hasNextPage,
    busy: earnings.isFetchingNextPage,
    failed: earnings.isFetchNextPageError,
    load: () => void earnings.fetchNextPage(),
  };

  if (wide) {
    // From 768 px: a tab of its own, so its title and no way "back"; the totals in the left rail, the history beside it.
    return (
      <div className={cn(FIT_FRAME, "flex flex-col gap-6")}>
        <PageTitle>Earnings</PageTitle>
        <div className="grid grid-cols-1 items-start gap-4 xl:cols-rail-lg">
          <div className="flex min-w-0 flex-col gap-4">
            {owner ? <Totals owner={owner} heading /> : <TotalsSkeleton />}
          </div>
          <div className="flex min-w-0 flex-col gap-4">
            {since !== null && <StaleNotice updatedAt={since} />}
            {owner && <WeeksTile owner={owner} />}
            {owner && entries ? (
              <History entries={entries} next={next} />
            ) : earnings.isError ? (
              <ErrorState
                error={earnings.error}
                what="your earnings"
                onRetry={() => void earnings.refetch()}
                retrying={earnings.isFetching}
              />
            ) : (
              <HistorySkeleton />
            )}
          </div>
        </div>
      </div>
    );
  }

  return (
    <Page title="Earnings">
      {since !== null && <StaleNotice updatedAt={since} />}
      {owner && entries ? (
        <>
          <Totals owner={owner} />
          <WeeksTile owner={owner} />
          <History entries={entries} next={next} />
        </>
      ) : earnings.isError ? (
        <ErrorState
          error={earnings.error}
          what="your earnings"
          onRetry={() => void earnings.refetch()}
          retrying={earnings.isFetching}
        />
      ) : (
        <EarningsSkeleton />
      )}
    </Page>
  );
}

/** The last 8 weeks as bars, and where the payouts are. */
function WeeksTile({ owner }: { owner: OwnerEarnings }) {
  return (
    <Tile as="section" aria-labelledby="weeks-title" className="flex flex-col gap-2 xl:p-6">
      <SectionHeader
        id="weeks-title"
        action={
          <Link href={HOST_PATHS.payouts} className="text-small font-semibold underline">
            Payouts
          </Link>
        }
      >
        The last 8 weeks
      </SectionHeader>
      <WeeksBars weeks={owner.weeks} />
    </Tile>
  );
}

/** The totals, this week and the hours rented, the free-beta note, and each machine when there are several. */
function Totals({ owner, heading = false }: { owner: OwnerEarnings; heading?: boolean }) {
  return (
    <Tile
      tone="raised"
      size={heading ? "lg" : undefined}
      as="section"
      aria-label="Totals"
      data-testid="totals"
      className="flex flex-col gap-4 xl:p-6"
    >
      <div className="flex flex-col gap-1">
        <p className="text-small font-semibold text-ink-subtle">All laptops, in total</p>
        <Money paise={owner.totalPaise} className="block text-timer" />
      </div>
      <StatGrid>
        <Figure label="This week">
          <Money paise={owner.weekPaise} />
        </Figure>
        <Figure label="Hours rented">{formatMinutes(owner.minutesRentedThisWeek)}</Figure>
      </StatGrid>
      <PayoutNote />
      {owner.machines.length > 1 && (
        <ul aria-label="Each laptop" className="flex flex-col divide-y divide-hairline-strong">
          {owner.machines.map((machine) => (
            <li key={machine.hostId} className="flex min-h-touch items-center justify-between gap-2 py-2">
              <span className="text-small font-semibold break-words">
                {machine.name}
                {machine.removed && <span className="font-normal text-ink-subtle"> (removed)</span>}
              </span>
              <Money paise={machine.earnedPaise} className="text-small font-semibold" />
            </li>
          ))}
        </ul>
      )}
    </Tile>
  );
}

/** Every credit and giveback, newest first, a page at a time. */
function History({
  entries,
  next,
}: {
  entries: EarningsEntry[];
  next: { has: boolean; busy: boolean; failed: boolean; load: () => void };
}) {
  return (
    <section aria-labelledby="history-title" className="flex flex-col gap-1">
      <SectionHeader id="history-title">History</SectionHeader>
      <div className="flex flex-col gap-4">
        {entries.length === 0 ? (
          <EmptyState panel title="Nothing earned yet">
            Earnings show here.
          </EmptyState>
        ) : (
          <Tile as="div" className="px-4 py-0">
            <ul className="flex flex-col divide-y divide-hairline">
              {entries.map((entry) => (
                <EntryRow key={entry.id} entry={entry} />
              ))}
            </ul>
          </Tile>
        )}
        {next.has && (
          <Button variant="ghost" className="self-center" busy={next.busy} onClick={next.load}>
            Show older
          </Button>
        )}
        {next.failed && (
          <p className="text-small text-danger" role="alert">
            We couldn&apos;t load older entries. Try again.
          </p>
        )}
      </div>
    </section>
  );
}

/** The rail's raised card before the figures arrive: the same blocks and heights. */
function TotalsSkeleton() {
  return (
    <Tile
      tone="raised"
      size="lg"
      className="flex flex-col gap-4 xl:p-6"
      role="status"
      aria-label="Loading your earnings"
    >
      <div className="flex flex-col gap-1">
        <SkeletonLine size="small" width="w-1/3" />
        <SkeletonLine size="timer" width="w-1/2" />
      </div>
      <div className="grid grid-cols-2 gap-2">
        <div className="skeleton h-18 rounded-control" />
        <div className="skeleton h-18 rounded-control" />
      </div>
      <PayoutNote />
    </Tile>
  );
}

function HistorySkeleton() {
  return (
    <Tile as="div" aria-hidden="true" className="flex flex-col divide-y divide-hairline px-4 py-0">
      {[0, 1, 2, 3].map((key) => (
        <div key={key} className={ROW}>
          <div className="flex flex-1 flex-col gap-1">
            <SkeletonLine size="card" width="w-1/2" />
            <SkeletonLine size="small" width="w-1/3" />
          </div>
          <SkeletonLine size="card" width="w-1/4" />
        </div>
      ))}
    </Tile>
  );
}

/** Both sections' shape, as one block that the content replaces whole, so nothing in it moves. */
function EarningsSkeleton() {
  return (
    <div role="status" aria-label="Loading your earnings" className="flex flex-col gap-6">
      <Tile tone="raised" className="flex flex-col gap-4">
        <div className="flex flex-col gap-1">
          <SkeletonLine size="small" width="w-1/3" />
          <SkeletonLine size="timer" width="w-1/2" />
        </div>
        <div className="grid grid-cols-2 gap-2">
          <div className="skeleton h-18 rounded-control" />
          <div className="skeleton h-18 rounded-control" />
        </div>
        <PayoutNote />
      </Tile>
      <Tile as="div" className="flex flex-col divide-y divide-hairline px-4 py-0">
        {[0, 1, 2, 3].map((key) => (
          <div key={key} className={ROW}>
            <div className="flex flex-1 flex-col gap-1">
              <SkeletonLine size="card" width="w-1/2" />
              <SkeletonLine size="small" width="w-1/3" />
            </div>
            <SkeletonLine size="card" width="w-1/4" />
          </div>
        ))}
      </Tile>
    </div>
  );
}

function Figure({ label, children }: { label: string; children: React.ReactNode }) {
  return <StatTile label={label}>{children}</StatTile>;
}

/** One credit or giveback: what it was for and for how long, the machine and when, and the amount. */
function EntryRow({ entry }: { entry: EarningsEntry }) {
  const givenBack = entry.amountPaise < 0;
  return (
    <li className={ROW} data-kind={entry.kind} data-held={entry.payoutHeld || undefined}>
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <p className="text-card font-semibold break-words">
          {entry.label}
          {!givenBack && entry.minutes > 0 && ` · ${formatMinutes(entry.minutes)}`}
        </p>
        <p className="text-small text-ink-subtle first-letter:xl:hidden">
          {entry.machineName} · <RelativeTime value={entry.createdAt} />
        </p>
        {entry.kind === "recovered_after_payout" && (
          <p className="text-small text-ink-subtle">
            Taken from your unpaid earnings, never from your bank account
          </p>
        )}
        {entry.payoutHeld && (
          <p className="text-small font-semibold text-ink">Held from payout while a report is open</p>
        )}
      </div>
      <p className="hidden w-1/4 shrink-0 text-small text-ink-subtle first-letter:xl:block">
        {entry.machineName} · <RelativeTime value={entry.createdAt} />
      </p>
      <p className={cn("text-card font-semibold tabular xl:w-24 xl:text-end", !givenBack && "text-live")}>
        <span className="sr-only">{givenBack ? "Taken back" : "Earned"} </span>
        <span aria-hidden="true">{givenBack ? "−" : "+"}</span>
        <Money paise={Math.abs(entry.amountPaise)} />
      </p>
    </li>
  );
}
