import { formatMoney } from "@/lib/money";
import {
  DEFAULT_OCCUPANCY,
  earnings,
  earningsDetail,
  middlePrice,
  OCCUPANCY_CHOICES,
  priceHint,
} from "../calculator";
import type { HourlyRange } from "../pricing";
import { HOST_CLASSES } from "../gpus";
import { HOST_PATH, HOST_QUESTIONS_SHORT, HOST_SHARE } from "../marketing/content";
import { CurrencyChoice, OpenCountries } from "../marketing/countries";
import { Actions, Faq, FinalCall, Hero, Sandbox, SectionHead, Story } from "../marketing/sections";
import { DOCS, type EntryLinks } from "../paths";
import { column, exampleTag, largeButton, link, primaryButton, secondaryButton } from "../ui";

const REQUIREMENTS = [
  "Windows 10 or 11",
  "An NVIDIA RTX graphics card with 8 GB or more",
  "Power, and internet that stays on",
  "Some free disk",
] as const;

const field =
  "mt-1 min-h-control w-full rounded-control border border-control bg-surface-1 px-button text-body text-ink pointer-coarse:min-h-touch";

/**
 * The Windows app's download (ADR 0034): "Windows app: coming soon" in the page as built, swapped in place for the
 * Download for Windows button, with its version and size, by src/site/islands/release.ts once the API says a release
 * exists. Both fill the same box, so nothing moves; never a download that isn't there.
 */
function WindowsDownload({ apiUrl }: { apiUrl: string | null }) {
  return (
    <div className="flex min-h-10 items-center gap-2" data-download="" data-api={apiUrl ?? ""}>
      <a
        data-role="download"
        hidden
        href={apiUrl ? `${apiUrl}/v1/agent-releases/latest/setup` : undefined}
        className={`${secondaryButton} ${largeButton}`}
      >
        Download for Windows
      </a>
      <span data-role="download-meta" hidden className="text-small text-ink tabular" />
      <span data-role="download-soon" className="text-small text-ink">
        Windows app: coming soon
      </span>
    </div>
  );
}

/**
 * The host pitch (ADR 0029, web/DESIGN.md "Marketing expression"): what hosting is, beside the earnings card; how it
 * works, told by scrolling; how it will keep the host safe, with the sandbox as an exploded view; what it takes; an honest
 * earnings calculator (src/site/calculator.ts, wired by src/site/islands/earn.ts), whose figures are arithmetic on what
 * the person chooses, saying occupancy depends on demand and may be low at first; the questions; and one way in.
 */
export function Earn({
  apiUrl,
  links,
  typical,
}: {
  apiUrl: string | null;
  links: EntryLinks;
  typical: Record<number, HourlyRange>;
}) {
  // The calculator as built: 12 GB at the middle of its typical range, 8 hours a day, at the usual occupancy.
  const range = typical[12];
  const startPrice = range ? middlePrice(range) : "";
  const start = earnings({
    pricePerHour: startPrice,
    hoursFreePerDay: 8,
    occupancyPercent: DEFAULT_OCCUPANCY,
  });
  return (
    <div className="mk">
      <Hero
        id="earn-title"
        kicker="For hosts"
        lines={["Earn with", "your GPU."]}
        lede={`Rent it out while you're away. You set the price and keep ${HOST_SHARE}%.`}
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <a href={links.startHosting} className={`${primaryButton} ${largeButton}`}>
              Start hosting
            </a>
            <WindowsDownload apiUrl={apiUrl} />
          </div>
        }
        note="Hosting opens after our safety tests. Payouts start with the paid pilot."
      />
      <Story id="how" title="How it works" paths={[HOST_PATH]} />
      <Sandbox
        id="safety"
        title="How hosting will keep you safe"
        note={
          <a href={`${DOCS}hosting/`} className={link}>
            Read the host guide
          </a>
        }
      />
      <section className={`${column} pb-24 md:pb-32`} aria-labelledby="requirements">
        <SectionHead id="requirements" title="What you need" />
        <ul className="mt-12 grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4" data-reveal="stagger">
          {REQUIREMENTS.map((item, index) => (
            <li key={item} className="mk-panel flex min-h-40 flex-col justify-between gap-6 p-6">
              <span className="mk-step-n">{String(index + 1).padStart(2, "0")}</span>
              <span className="text-card">{item}</span>
            </li>
          ))}
        </ul>
      </section>

      <section
        className={`${column} pb-24 md:pb-32`}
        aria-labelledby="calculator"
        data-calculator=""
        data-live-prices=""
        data-api={apiUrl ?? ""}
        data-typical={JSON.stringify(typical)}
      >
        <div className="flex flex-col gap-4">
          <h2 id="calculator" className="mk-h2 max-w-form text-title text-ink md:text-hero" data-lines="">
            What could it earn?
          </h2>
          <p className="text-small text-ink-subtle">
            <span className={exampleTag}>Estimate</span>
          </p>
          <CurrencyChoice typical={typical} />
        </div>
        <div className="mt-12 grid grid-cols-1 gap-4 md:grid-cols-12 md:gap-6">
          <div className="mk-panel grid grid-cols-1 gap-4 p-6 md:col-span-5 md:p-8" data-cursor="panel">
            <label className="block text-small font-medium">
              Your GPU's memory
              <select id="calc-class" defaultValue="12" className={field}>
                {HOST_CLASSES.map((gpu) => (
                  <option key={gpu.gb} value={gpu.gb}>
                    {gpu.gb} GB
                  </option>
                ))}
              </select>
            </label>
            <div>
              <label className="block text-small font-medium" htmlFor="calc-price">
                Your price an hour
              </label>
              <input
                id="calc-price"
                inputMode="decimal"
                autoComplete="off"
                defaultValue={startPrice}
                aria-describedby="calc-price-hint"
                className={`${field} tabular`}
              />
              <p
                id="calc-price-hint"
                className="mt-1 min-h-4.5 text-caption text-ink-subtle"
                data-role="hint"
              >
                {range ? priceHint(range, "typical") : ""}
              </p>
            </div>
            <label className="block text-small font-medium">
              Hours a day your laptop is free to rent
              <input
                id="calc-hours"
                type="number"
                min={1}
                max={24}
                step={1}
                defaultValue={8}
                className={`${field} tabular`}
              />
            </label>
            <label className="block text-small font-medium">
              Share of those hours that get rented
              <select id="calc-occupancy" defaultValue={String(DEFAULT_OCCUPANCY)} className={field}>
                {OCCUPANCY_CHOICES.map((choice) => (
                  <option key={choice} value={choice}>
                    {choice}%
                  </option>
                ))}
              </select>
            </label>
          </div>
          <div
            className="mk-panel flex flex-col justify-between gap-6 p-6 md:col-span-7 md:p-8"
            role="group"
            aria-label="Estimated earnings"
            data-cursor="panel"
          >
            <div aria-live="polite" className="grid grid-cols-1 gap-6" data-role="result">
              <div>
                <p className="text-small text-ink-subtle">You keep, a day</p>
                <p className="tabular text-title text-live md:text-hero" data-role="per-day">
                  {start ? formatMoney(start.hostPerDay) : ""}
                </p>
              </div>
              <div>
                <p className="text-small text-ink-subtle">You keep, in 30 days</p>
                <p className="tabular text-hero text-live md:text-statement" data-role="per-month">
                  {start ? formatMoney(start.hostPerMonth) : ""}
                </p>
              </div>
              <p className="min-h-15 text-small text-ink-subtle" data-role="detail">
                {start ? earningsDetail(start) : ""}
              </p>
            </div>
            <p className="text-small text-ink">Occupancy depends on demand; early on it may be low.</p>
          </div>
        </div>
      </section>

      <OpenCountries side="hosting" apiUrl={apiUrl} />
      <Faq id="faq" questions={HOST_QUESTIONS_SHORT} />
      <FinalCall
        id="final"
        title="Let it earn its keep."
        actions={<Actions primary={{ href: links.startHosting, label: "Start hosting" }} />}
      />
    </div>
  );
}
