import { GPU_CLASSES } from "../gpus";
import { CurrencyChoice } from "../marketing/countries";
import { typicalPrice, type HourlyRange } from "../pricing";
import { sectionTitle } from "../ui";

/** A row's place on the page, 96 px high whatever it holds, so what arrives never moves anything. */
const ROW =
  "flex h-24 flex-col justify-center rounded-card border border-hairline bg-surface-1 px-6 text-ink";

/**
 * The prices by GPU memory (ADR 0029): one row each, drawn with the price table's typical range and labelled so, which
 * src/site/islands/pricing.ts replaces in place with the live range from GET /v1/public/availability once it's known,
 * with whether any are online now. Nothing waits to be filled and nothing moves. Its section is the island's
 * `[data-live-prices]`, which the caller opens.
 */
export function LivePrices({
  typical,
  title = "What a GPU costs",
}: {
  typical: Record<number, HourlyRange>;
  title?: string;
}) {
  return (
    <>
      <h2 id="prices" className={sectionTitle}>
        {title}
      </h2>
      <ul className="mt-4 grid grid-cols-1 gap-2 md:grid-cols-2 md:gap-4">
        {GPU_CLASSES.map((gpu) => (
          <li key={gpu.gb} className={ROW} data-class-row={gpu.gb}>
            <p className="flex items-center justify-between text-card">
              <span>{gpu.gb} GB GPU memory</span>
              <span data-role="online" className="text-small font-medium text-ink-subtle" hidden></span>
            </p>
            <p data-role="price" className="tabular h-6 text-card text-ink">
              {typicalPrice(typical, gpu.gb)}
            </p>
            <p data-role="kind" className="h-4.5 text-caption text-ink-subtle">
              Typical
            </p>
          </li>
        ))}
      </ul>
      <div className="mt-2 flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
        <p className="min-h-touch text-caption text-ink-subtle" data-role="status" aria-live="polite">
          Typical prices, from our price table. Live prices take their place when enough hosts are online.
        </p>
        <CurrencyChoice typical={typical} />
      </div>
      <p data-role="credit" className="mt-2 min-h-6 text-body text-ink-subtle"></p>
    </>
  );
}
