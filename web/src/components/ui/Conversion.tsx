import { formatMoney } from "@/lib/money";
import { formatDay } from "@/lib/time";

/**
 * A price that was another currency's first (ADR 0066), said plainly: what the host asks, whose rates, of which day, and that our
 * margin is in the price already. Drawn only when there is a conversion, so nobody paying in the host's currency sees it.
 */
export function Conversion({
  hostPrices,
  ratesFrom,
  ratesOf,
  marginPercent,
}: {
  hostPrices: { currency: string; min: number; max: number }[];
  ratesFrom: string;
  ratesOf: string;
  marginPercent: number;
}) {
  const asked = hostPrices
    .map(({ currency, min, max }) =>
      min === max
        ? formatMoney(min, currency)
        : `${formatMoney(min, currency)} to ${formatMoney(max, currency)}`,
    )
    .join(", ");
  return (
    <p className="text-caption text-ink-subtle tabular">
      The host asks {asked} an hour. Converted at the {ratesFrom}&apos;s rate of {formatDay(ratesOf)}, with
      our {marginPercent}% included. The rate is fixed when you book.
    </p>
  );
}
