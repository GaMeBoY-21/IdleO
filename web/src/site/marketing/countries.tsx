import { countries, CURRENCIES } from "../currency";
import type { HourlyRange } from "../pricing";
import { band, column, largeButton, secondaryButton, tile } from "../ui";

const control =
  "min-h-control rounded-control border border-control bg-surface-1 px-button text-body text-ink pointer-coarse:min-h-touch";
const field = `mt-1 w-full ${control}`;

/**
 * Which currency the page's prices are in (ADR 0066): the visitor's, once src/site/islands/availability.ts knows it, and
 * theirs to change; `typical` gives the example panels the rate they were converted at. Hidden until then: without the API's rates a page has only its rupee prices.
 */
export function CurrencyChoice({ typical }: { typical: Record<number, HourlyRange> }) {
  return (
    <label
      className="invisible flex items-center gap-2 text-small text-ink-subtle"
      data-currency=""
      data-built={Object.values(typical)[0]?.max}
    >
      Prices in
      <select defaultValue="INR" className={control}>
        {CURRENCIES.map((code) => (
          <option key={code}>{code}</option>
        ))}
      </select>
    </label>
  );
}

/**
 * Where IdleO is open (ADR 0066), said plainly: India as built, and what the API says once it answers
 * (src/site/islands/countries.ts), which also offers everyone else a way to be told, once, when theirs opens.
 */
export function OpenCountries({ side, apiUrl }: { side: "renting" | "hosting"; apiUrl: string | null }) {
  const id = `open-${side}`;
  return (
    <section
      className={`${column} ${band}`}
      aria-labelledby={id}
      data-countries={side}
      data-api={apiUrl ?? ""}
    >
      <div className={`grid grid-cols-1 gap-6 md:grid-cols-12 ${tile}`}>
        <div className="flex flex-col gap-2 md:col-span-7">
          <h2 id={id} className="text-section text-ink">
            {side === "renting" ? "Where you can rent" : "Where you can host"}
          </h2>
          <p className="text-body text-ink-muted" data-role="open">
            Open now: India.
          </p>
          <p className="text-small text-ink-subtle">
            Other countries open one at a time, once we can take payments
            {side === "hosting" ? ", pay hosts" : ""} and meet the law there.
          </p>
        </div>
        <form className="invisible flex flex-col gap-4 md:col-span-5">
          <label className="block text-small font-medium">
            Your country
            <select required defaultValue="" className={field}>
              <option value="">Choose it</option>
              {countries().map((country) => (
                <option key={country.code} value={country.code}>
                  {country.name}
                </option>
              ))}
            </select>
          </label>
          <label className="block text-small font-medium">
            Your email
            <input required type="email" autoComplete="email" maxLength={254} className={field} />
          </label>
          <button type="submit" className={`${secondaryButton} ${largeButton}`}>
            Tell me when it opens
          </button>
          <p className="min-h-touch text-small text-ink-subtle" data-role="said" aria-live="polite">
            One email, the day it opens, and nothing else. Then we delete your address.
          </p>
        </form>
      </div>
    </section>
  );
}
