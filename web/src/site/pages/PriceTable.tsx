import type { ReactNode } from "react";
import { GPU_CLASSES } from "../gpus";
import { CurrencyChoice } from "../marketing/countries";
import { typicalPrice, type HourlyRange } from "../pricing";

/**
 * The prices by GPU memory (ADR 0029), one table on the home page, Rent and Pricing: a row each, drawn with the price
 * table's typical range and labelled so, which src/site/islands/prices.ts replaces in place with the live range from
 * GET /v1/public/availability once it's known, and one line over the table says which they are, so no row has to
 * repeat it. Nothing waits to be filled and nothing moves. `head` is the section's own title, on the currency choice's line.
 */
export function PriceTable({
  apiUrl,
  typical,
  head,
  compact = false,
}: {
  apiUrl: string | null;
  typical: Record<number, HourlyRange>;
  head: ReactNode;
  /** The size and its price only, for a panel beside a headline. */
  compact?: boolean;
}) {
  return (
    <div data-live-prices="" data-api={apiUrl ?? ""}>
      <div className="mb-6 flex flex-wrap items-end justify-between gap-x-6 gap-y-2">
        {head}
        <CurrencyChoice typical={typical} />
        <p data-role="status" aria-live="polite" className="price-status w-full text-small text-ink-subtle">
          Typical prices, from our price table, until enough hosts are online.
        </p>
      </div>
      <table className="site-table price-table">
        <thead>
          <tr>
            <th scope="col">GPU memory</th>
            {!compact && <th scope="col">Cards with this much</th>}
            {!compact && <th scope="col">Typically runs</th>}
            <th scope="col" className="text-end">
              {compact ? "Price" : "Price, charged by the minute"}
            </th>
          </tr>
        </thead>
        <tbody>
          {GPU_CLASSES.map((gpu) => (
            <tr key={gpu.gb} data-class-row={gpu.gb}>
              <th scope="row" className="tabular text-card text-ink">
                {gpu.gb} GB
              </th>
              {!compact && <td>{[...gpu.cards.slice(0, 2), gpu.cards.at(-1)].join(", ")}</td>}
              {!compact && <td>{gpu.inference}</td>}
              <td className="text-end">
                <span data-role="kind" hidden className="me-4 text-caption">
                  Typical
                </span>
                <span data-role="price" className="tabular text-card text-ink">
                  {typicalPrice(typical, gpu.gb)}
                </span>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {!compact && <p data-role="credit" className="mt-4 min-h-5 text-small text-ink-subtle" />}
    </div>
  );
}
