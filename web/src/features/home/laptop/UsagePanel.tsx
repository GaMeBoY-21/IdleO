import { dateFormat } from "@/lib/region";
import { useUsage } from "@/api/home";
import { Bars, BarsSkeleton } from "@/components/ui/Bars";
import { buttonClasses } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { Skeleton } from "@/components/ui/Skeleton";
import { formatMinutes } from "@/lib/hosting";
import { formatMoney } from "@/lib/money";

const dayOfMonth = (date: string) => Number(date.slice(8, 10));
const spokenDay = dateFormat({ day: "numeric", month: "long", timeZone: "UTC" });

/**
 * This month's use (ADR 0058), the strip's second figure: what the renter spent and for how many minutes, each day so far as a small bar, all the
 * server's (`GET /v1/usage`). Asked for once the screen has painted; its skeleton is the same size. A month with nothing
 * yet says so, and where to start.
 */
export function UsagePanel({ enabled }: { enabled: boolean }) {
  const usage = useUsage(enabled);
  const month = usage.data;
  return (
    <section aria-labelledby="usage-title" className="basis-1/2">
      <h2 id="usage-title" className="flex min-h-control items-center text-small font-medium text-ink-subtle">
        This month
      </h2>
      {usage.isError ? (
        <p className="flex min-h-14 flex-wrap items-center gap-2 text-small text-ink-subtle">
          Couldn&apos;t load this month&apos;s use.
          <button type="button" className={buttonClasses("secondary")} onClick={() => void usage.refetch()}>
            Try again
          </button>
        </p>
      ) : (
        // The figure and its line at the start, as the credit's beside it; the days' bars at the end, as tall as both.
        <div className="flex min-h-16 items-start gap-6">
          {/* At least as wide as the figure's skeleton, so the bars don't move when the figure arrives. */}
          <div className="flex min-w-40 shrink-0 flex-col tabular">
            <span className="flex min-h-9 items-center text-hero">
              {month ? <Money paise={month.spentPaise} /> : <Skeleton className="h-8 w-40" />}
            </span>
            <span className="min-h-5 text-small text-ink-subtle">
              {month && <>{formatMinutes(month.minutes)} of GPU time</>}
            </span>
          </div>
          <div className="min-w-0 flex-1">
            {month && month.spentPaise === 0 ? (
              <p className="flex h-16 items-center text-small text-ink-subtle">
                Nothing yet this month. A first session shows here, a bar a day.
              </p>
            ) : month ? (
              <Bars
                label="Spent each day this month"
                bars={month.days.map((day) => ({
                  key: day.date,
                  value: day.spentPaise,
                  // Every fifth day and today are named under their bar; the rest are a screen reader's only.
                  label:
                    dayOfMonth(day.date) % 5 === 0 || day === month.days.at(-1)
                      ? String(dayOfMonth(day.date))
                      : "",
                  spoken: `${spokenDay(new Date(`${day.date}T00:00:00Z`))}, ${formatMoney(day.spentPaise)}`,
                }))}
              />
            ) : (
              <div className="h-16">
                <BarsSkeleton count={30} />
              </div>
            )}
          </div>
        </div>
      )}
    </section>
  );
}
