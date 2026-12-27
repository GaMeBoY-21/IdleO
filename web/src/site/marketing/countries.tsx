import { countries, CURRENCIES } from "../currency";
import type { HourlyRange } from "../pricing";
import { bandTitle, field, fieldLabel, secondaryButton } from "../ui";
import { section } from "./sections";

/**
 * Which currency the page's prices are in (ADR 0066): the visitor's, once src/site/islands/availability.ts knows it, and
 * theirs to change; `typical` gives the example panels the rate they were converted at. Hidden until then: without the API's rates a page has only its rupee prices.
 */
export function CurrencyChoice({ typical }: { typical: Record<number, HourlyRange> }) {
  return (
    <label
      className="invisible flex shrink-0 items-center gap-2 whitespace-nowrap text-small text-ink-subtle"
      data-currency=""
      data-built={Object.values(typical)[0]?.max}
    >
      Prices in
      <select defaultValue="INR" className={field}>
        {CURRENCIES.map((code) => (
          <option key={code}>{code}</option>
        ))}
      </select>
    </label>
  );
}

/**
 * Where IdleO is open (ADR 0066), said plainly in one strip: India as built, and what the API says once it answers
 * (src/site/islands/countries.ts), which also offers everyone else a way to be told, once, when theirs opens.
 */
export function OpenCountries({ side, apiUrl }: { side: "renting" | "hosting"; apiUrl: string | null }) {
  const id = `open-${side}`;
  return (
    <section
      className={`${section} open-countries`}
      aria-labelledby={id}
      data-countries={side}
      data-api={apiUrl ?? ""}
    >
      <div className="flex flex-col gap-1">
        <h2 id={id} className={bandTitle}>
          {side === "renting" ? "Where you can rent" : "Where you can host"}
        </h2>
        <p className="text-body text-ink-muted" data-role="open">
          Open now: India.
        </p>
      </div>
      <form className="invisible">
        <label className={fieldLabel}>
          Your country
          <select required defaultValue="" className={field}>
            <option value="">Choose a country</option>
            {countries().map((country) => (
              <option key={country.code} value={country.code}>
                {country.name}
              </option>
            ))}
          </select>
        </label>
        <label className={fieldLabel}>
          Your email
          <input required type="email" autoComplete="email" maxLength={254} className={field} />
        </label>
        <button type="submit" className={`${secondaryButton} self-end`}>
          Tell me when it opens
        </button>
        <p className="text-small text-ink-subtle" data-role="said" aria-live="polite">
          Somewhere else? One email, the day it opens there. Then we delete your address.
        </p>
      </form>
    </section>
  );
}
