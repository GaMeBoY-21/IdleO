import { dateFormat } from "@/lib/region";
import { Bars, BarsSkeleton } from "@/components/ui/Bars";
import type { components } from "@/api/schema.gen";
import { formatMoney } from "@/lib/money";

type Day = components["schemas"]["EarningsDay"];
type Week = components["schemas"]["EarningsWeek"];

const weekday = dateFormat({ weekday: "long", timeZone: "UTC" });

/** The day's date is a calendar date where the owner is; read as UTC midnight it names the same weekday everywhere. */
const dayName = (date: string) => weekday(new Date(`${date}T00:00:00Z`));

/**
 * The last 7 days as bars on the raised card: each as tall as its share of the busiest day, in volt, today in full, a
 * day with nothing a thin line. Each day is a list item with its name and amount for a screen reader.
 */
export function WeekBars({ days, tall = false }: { days: Day[]; tall?: boolean }) {
  return (
    <Bars
      label="Earned each day, the last 7 days"
      tall={tall}
      bars={days.map((day) => ({
        key: day.date,
        value: day.earnedPaise,
        label: tall ? dayName(day.date).slice(0, 3) : dayName(day.date).charAt(0),
        spoken: `${dayName(day.date)}, ${formatMoney(day.earnedPaise)}`,
      }))}
    />
  );
}

/** The bars' shape before the figures arrive: the same box. */
export function WeekBarsSkeleton() {
  return <BarsSkeleton count={7} />;
}

const weekOf = dateFormat({ day: "numeric", month: "short" });
const dayOf = dateFormat({ day: "numeric" });
const monthOf = dateFormat({ month: "numeric" });

/** The last 8 weeks from Monday as bars (ADR 0058), this week last: each named by its Monday. */
export function WeeksBars({ weeks }: { weeks: Week[] }) {
  return (
    <Bars
      label="Earned each week, the last 8 weeks"
      bars={weeks.map((week, index) => ({
        key: week.startsAt,
        value: week.earnedPaise,
        // The month only where it changes, and on this week.
        label:
          index > 0 &&
          index < weeks.length - 1 &&
          monthOf(new Date(week.startsAt)) === monthOf(new Date(weeks[index - 1]!.startsAt))
            ? dayOf(new Date(week.startsAt))
            : weekOf(new Date(week.startsAt)),
        spoken: `The week from ${weekOf(new Date(week.startsAt))}, ${formatMoney(week.earnedPaise)}`,
      }))}
    />
  );
}
