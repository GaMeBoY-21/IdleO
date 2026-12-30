import { useState } from "react";
import { useDemand, usePriceBand, type Host, type OwnerEarnings } from "@/api/hosting";
import type { components } from "@/api/schema.gen";
import { usePayoutHistory, usePayoutSummary } from "@/api/payouts";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import { AppLink } from "@/components/ui/AppLink";
import { Select } from "@/components/ui/Inputs";
import { Bars, BarsSkeleton } from "@/components/ui/Bars";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { cn } from "@/lib/cn";
import { HOURS_OFFERED, reliabilityRaisers, reliabilityWord, weekEstimate } from "@/lib/hosting";
import { formatMoney, formatMoneyRange } from "@/lib/money";
import { nextPayoutDay, payoutStatus } from "@/lib/payouts";
import { siteLink } from "@/lib/site-links";
import { formatDay, formatTime } from "@/lib/time";
import { HELP_VIRTUALIZATION } from "@/site/paths";
import { HOST_PATHS } from "@/sites/host/paths";
import { WeeksBars } from "../WeekBars";

/** A figure's place before it arrives, its own height. */
export const waiting = <SkeletonLine size="title" width="w-24" />;

const MORE = "text-small font-medium underline-offset-4 hover:underline";

/**
 * The earnings on the host site's home (ADR 0058), one strip: this week, what's pending, the next payout's day and
 * amount, and the last 8 weeks as bars. Every figure is the server's; the payouts' once the screen has painted.
 */
export function EarningsStrip({
  owner,
  enabled,
  restoredAt,
}: {
  owner: OwnerEarnings | undefined;
  enabled: boolean;
  restoredAt: number | null;
}) {
  const summary = usePayoutSummary(enabled).data;
  const nextAmount =
    summary && summary.availablePaise >= summary.minimumPaise ? summary.availablePaise : null;
  return (
    <section aria-labelledby="week-title">
      <h2 id="week-title" className="sr-only">
        Earned this week, all laptops
      </h2>
      <StatGrid>
        <StatTile
          large
          label="Earned this week"
          className="basis-1/4"
          note={
            // Its line is there from the start, so the total arriving moves nothing.
            owner ? (
              <>
                <Money paise={owner.totalPaise} /> in total
                {restoredAt !== null && (
                  <>
                    {" "}
                    · from <span className="tabular">{formatTime(restoredAt)}</span>, refreshing
                  </>
                )}
              </>
            ) : null
          }
        >
          {owner ? <Money paise={owner.weekPaise} /> : waiting}
        </StatTile>
        <StatTile large label="Pending" note="Waits 7 days">
          {summary ? <Money paise={summary.pendingPaise} /> : waiting}
        </StatTile>
        <StatTile large label="Next payout" note={nextAmount !== null && <Money paise={nextAmount} />}>
          {summary ? nextPayoutDay(summary, formatDay) : waiting}
        </StatTile>
        <StatTile
          className="figure-wide"
          label={
            <span className="flex items-center justify-between gap-4">
              The last 8 weeks
              <AppLink href={HOST_PATHS.earnings} className={MORE}>
                All earnings
              </AppLink>
            </span>
          }
        >
          {owner ? <WeeksBars weeks={owner.weeks} /> : <BarsSkeleton count={8} />}
        </StatTile>
      </StatGrid>
    </section>
  );
}

const hourLabel = (hour: number) =>
  hour === 0 ? "12a" : hour === 12 ? "12p" : hour < 12 ? `${hour}` : `${hour - 12}`;

type DemandData = components["schemas"]["Demand"];

const clockHour = (hour: number) => `${hour % 12 || 12} ${hour < 12 ? "am" : "pm"}`;

/** What to expect, in one frame: the demand for the first laptop's GPU, its score, and the last payouts where asked. */
export function OutlookStrip({
  host,
  enabled,
  payouts = true,
}: {
  host: Host | undefined;
  enabled: boolean;
  payouts?: boolean;
}) {
  return (
    <div className={cn("figures", payouts && "min-h-host-panel")}>
      <Demand host={host} enabled={enabled} />
      <Score host={host} />
      {payouts && <RecentPayouts enabled={enabled} />}
    </div>
  );
}

/**
 * "Demand for your GPU" (ADR 0058): when renters asked for a GPU this laptop could run, by hour of the owner's day over the last
 * 28 days, from the platform's own bookings and the ones that found no host; and what similar laptops ask, from its
 * price band. With too few bookings it says so rather than draw a pattern from noise.
 */
function Demand({ host, enabled }: { host: Host | undefined; enabled: boolean }) {
  const vram = host?.gpus[0]?.vramMb;
  const demand = useDemand(vram, enabled);
  const band = usePriceBand(host?.id ?? "", enabled && host !== undefined);
  const busiest = [...(demand.data?.hours ?? [])].sort((a, b) => b.asked - a.asked).slice(0, 3);
  return (
    <section aria-labelledby="demand-title" className="figure-wide">
      <SectionHeader id="demand-title">Demand for your GPU</SectionHeader>
      {demand.data ? (
        <>
          {/* Two lines kept, so whichever sentence it is, the bars stay put. */}
          <p className="min-h-10 text-small text-ink-subtle">
            {demand.data.enough
              ? `In the last ${demand.data.days} days renters asked for a GPU like this ${demand.data.asked} times, most around ${busiest.map((hour) => clockHour(hour.hour)).join(", ")}; ${demand.data.unmet} found no host free.`
              : `Too few bookings in the last ${demand.data.days} days to show a pattern yet (${demand.data.asked}).`}
          </p>
          <Bars
            label="Bookings a GPU like this could run, by hour of the day"
            bars={demand.data.hours.map((hour) => ({
              key: String(hour.hour),
              value: hour.asked,
              label: hour.hour % 6 === 0 ? hourLabel(hour.hour) : "",
              spoken: `${hour.hour}:00, ${hour.asked} asked, ${hour.unmet} found no host`,
            }))}
          />
          {demand.data.enough && <Week demand={demand.data} price={host?.listing} />}
          <p className="min-h-5 text-small text-ink-subtle">
            {band.data && band.data.sampleSize > 0
              ? `Similar laptops ask ${formatMoneyRange(band.data.lowPerHour, band.data.highPerHour)} an hour.`
              : "No similar laptops to compare a price with yet."}
          </p>
        </>
      ) : (
        <div role="status" aria-label="Loading demand" className="flex flex-col gap-1">
          <div className="min-h-10">
            <SkeletonLine size="small" width="w-3/4" />
          </div>
          <BarsSkeleton count={24} />
          <SkeletonLine size="small" width="w-1/2" />
        </div>
      )}
    </section>
  );
}

/** What a week at the owner's hours might bring, at their price (ADR 0107). */
function Week({ demand, price }: { demand: DemandData; price: Host["listing"] }) {
  const [chosen, setChosen] = useState(HOURS_OFFERED[0]!.id);
  const hours = HOURS_OFFERED.find((offered) => offered.id === chosen) ?? HOURS_OFFERED[0]!;
  const week = price ? weekEstimate(demand, hours, price.pricePerHour) : null;
  return (
    <div className="flex flex-col gap-1">
      <Select
        label="Your hours"
        data-testid="demand-hours"
        value={chosen}
        onChange={(event) => setChosen(event.target.value)}
      >
        {HOURS_OFFERED.map((offered) => (
          <option key={offered.id} value={offered.id}>
            {offered.label}
          </option>
        ))}
      </Select>
      <p className="text-small text-ink-subtle" data-testid="demand-week">
        {week && price
          ? `About ${week.asked} requests a week in those hours. Estimate: ${formatMoney(week.keep, price.currency)} a week to you, before electricity, if ${Math.max(1, demand.laptops)} laptops like yours share them equally.`
          : "Set a price to see what a week might bring."}
      </p>
    </div>
  );
}

/** The host score, plainly (ADR 0058): the first laptop's word for it, and what would raise it. */
function Score({ host }: { host: Host | undefined }) {
  return (
    <section aria-labelledby="score-title" className="basis-1/4">
      <SectionHeader id="score-title">Host score</SectionHeader>
      {host ? (
        <>
          <p className="text-title">{reliabilityWord(host.reliability.label)}</p>
          {host.rating && (
            <p className="text-small text-ink-subtle tabular">
              {host.rating.averageStars.toFixed(1)} stars from at least {host.rating.countAtLeast} renters
            </p>
          )}
          <ul className="flex flex-col gap-1 text-small text-ink-subtle">
            {reliabilityRaisers(host.reliability).map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
        </>
      ) : (
        <SkeletonLine size="title" width="w-1/2" />
      )}
    </section>
  );
}

/** The last payouts (ADR 0040), and the way to all of them. */
function RecentPayouts({ enabled }: { enabled: boolean }) {
  const history = usePayoutHistory(enabled);
  const payouts = history.data?.pages[0]?.payouts.slice(0, 3);
  return (
    <section aria-labelledby="recent-payouts-title" className="basis-1/4">
      <SectionHeader
        id="recent-payouts-title"
        action={
          <AppLink href={HOST_PATHS.payouts} className={MORE}>
            All
          </AppLink>
        }
      >
        Payouts
      </SectionHeader>
      {payouts ? (
        payouts.length === 0 ? (
          <p className="text-small text-ink-subtle">
            None yet. Earnings are paid every Monday once enough is available.{" "}
            <AppLink
              href={HOST_PATHS.payoutDetails}
              className="font-medium text-ink underline underline-offset-4"
            >
              Payout details
            </AppLink>
          </p>
        ) : (
          <ul className="flex flex-col divide-y divide-hairline text-small">
            {payouts.map((payout) => {
              const status = payoutStatus(payout.status);
              return (
                <li key={payout.id} className="flex items-baseline justify-between gap-4 py-2">
                  <span className="min-w-0">
                    {formatDay(payout.createdAt)}
                    <span
                      className={status.tone === "danger" ? "block text-danger" : "block text-ink-subtle"}
                    >
                      {status.label}
                    </span>
                  </span>
                  <span className="font-medium tabular">{formatMoney(payout.netPaise)}</span>
                </li>
              );
            })}
          </ul>
        )
      ) : (
        <div role="status" aria-label="Loading your payouts" className="flex flex-col gap-2 py-2">
          <SkeletonLine size="small" width="w-3/4" />
          <SkeletonLine size="small" width="w-1/2" />
        </div>
      )}
    </section>
  );
}

/** Help, small (ADR 0058): the Windows app, what to do when something's wrong, and writing to us. */
export function HelpTile() {
  const links = [
    { href: HOST_PATHS.add, label: "Download the Windows app" },
    { href: siteLink(`${HELP_VIRTUALIZATION}other/`), label: "The app says virtualization is off" },
    { href: HOST_PATHS.help, label: "All help" },
  ];
  return (
    <section aria-labelledby="help-title" className="flex flex-col gap-1">
      <SectionHeader id="help-title">Help</SectionHeader>
      <ul className="flex flex-col divide-y divide-hairline border-y border-hairline">
        {links.map((link) => (
          <li key={link.href}>
            <AppLink
              href={link.href}
              className="flex min-h-10 items-center text-small underline-offset-4 hover:underline pointer-coarse:min-h-touch"
            >
              {link.label}
            </AppLink>
          </li>
        ))}
      </ul>
    </section>
  );
}
