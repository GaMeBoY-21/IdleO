import { HOST_CARD, HOST_WINDOWS } from "@/lib/host-needs";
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
import { GPU_CLASSES } from "../gpus";
import { HOSTING_TODAY, HOST_QUESTIONS_SHORT, HOST_SHARE, HOST_STEPS } from "../marketing/content";
import { CurrencyChoice, OpenCountries } from "../marketing/countries";
import { Actions, Faq, FinalCall, Hero, Sandbox, section, SectionHead, Steps } from "../marketing/sections";
import { DOCS, type EntryLinks } from "../paths";
import {
  exampleTag,
  field,
  fieldLabel,
  largeButton,
  link,
  panel,
  primaryButton,
  secondaryButton,
} from "../ui";

const REQUIREMENTS = [
  HOST_WINDOWS,
  HOST_CARD,
  "Power, and internet that stays on",
  "Some free disk",
] as const;

/**
 * The Windows app's download (ADR 0034): "Windows app, by invite" in the page as built, swapped in place for the
 * Download for Windows button, with its version and size, by src/site/islands/release.ts once the API says a release
 * exists. Both fill the same box, so nothing moves; never a download that isn't there.
 */
function WindowsDownload({ apiUrl }: { apiUrl: string | null }) {
  return (
    <div
      className="flex min-h-10 flex-wrap items-center gap-x-4 gap-y-2"
      data-download=""
      data-api={apiUrl ?? ""}
    >
      <a
        data-role="download"
        hidden
        href={apiUrl ? `${apiUrl}/v1/agent-releases/latest/setup` : undefined}
        className={`${secondaryButton} ${largeButton}`}
      >
        Download for Windows
      </a>
      <span data-role="download-meta" hidden className="text-small text-ink-subtle tabular" />
      <span data-role="download-soon" className="text-small text-ink">
        Windows app, by invite
      </span>
    </div>
  );
}

/**
 * The host pitch (ADR 0029, web/DESIGN.md "The website"): what hosting is, beside an honest earnings calculator
 * (src/site/calculator.ts, wired by src/site/islands/earn.ts), whose figures are arithmetic on what the person chooses,
 * saying occupancy depends on demand and may be low at first; how it works, in three steps; how the laptop will be
 * protected; what it takes; the questions; and one way in.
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
  return (
    <>
      <Hero
        id="earn-title"
        kicker="For hosts, by invite"
        title="Earn with your GPU."
        lede={`Rent it out while you're away. You set the price and keep ${HOST_SHARE}%.`}
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <a href={links.startHosting} className={`${primaryButton} ${largeButton}`}>
              Start hosting
            </a>
            <WindowsDownload apiUrl={apiUrl} />
          </div>
        }
        note={`${HOSTING_TODAY} Payouts start with the paid pilot.`}
      >
        <Calculator apiUrl={apiUrl} typical={typical} />
      </Hero>
      <Steps id="how" title="How it works" steps={HOST_STEPS} />
      <Sandbox
        id="safety"
        title="How your laptop will be protected"
        hosting
        note="A renter's job will run in boxes inside boxes, with none of your folders shared. No sandbox is perfect, so keep Windows and the NVIDIA driver up to date."
        after={
          <a href={`${DOCS}hosting/`} className={link}>
            Read the host guide
          </a>
        }
      />
      <section className={section} aria-labelledby="requirements">
        <SectionHead id="requirements" title="What you need" />
        <ul className="mk-needs">
          {REQUIREMENTS.map((item) => (
            <li key={item} className="text-card text-ink">
              {item}
            </li>
          ))}
        </ul>
      </section>
      <OpenCountries side="hosting" apiUrl={apiUrl} />
      <Faq id="faq" questions={HOST_QUESTIONS_SHORT}>
        <FinalCall
          title="Let it earn its keep."
          actions={<Actions primary={{ href: links.startHosting, label: "Start hosting" }} />}
        />
      </Faq>
    </>
  );
}

/** What it could earn: 12 GB at the middle of its typical range, 8 hours a day, at the usual occupancy, as built. */
function Calculator({ apiUrl, typical }: { apiUrl: string | null; typical: Record<number, HourlyRange> }) {
  const range = typical[12];
  const startPrice = range ? middlePrice(range) : "";
  const start = earnings({
    pricePerHour: startPrice,
    hoursFreePerDay: 8,
    occupancyPercent: DEFAULT_OCCUPANCY,
  });
  return (
    <section
      className={`${panel} flex flex-col gap-6 p-6`}
      aria-labelledby="calculator"
      data-calculator=""
      data-live-prices=""
      data-api={apiUrl ?? ""}
      data-typical={JSON.stringify(typical)}
    >
      <div className="flex min-h-control flex-wrap items-center justify-between gap-2">
        <h2 id="calculator" className="flex items-center gap-2 text-section text-ink">
          What could it earn? <span className={exampleTag}>Estimate</span>
        </h2>
        <CurrencyChoice typical={typical} />
      </div>
      <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
        <label className={fieldLabel}>
          Your GPU&apos;s memory
          <select id="calc-class" defaultValue="12" className={field}>
            {GPU_CLASSES.map((gpu) => (
              <option key={gpu.gb} value={gpu.gb}>
                {gpu.gb} GB
              </option>
            ))}
          </select>
        </label>
        <label className={fieldLabel}>
          Your price an hour
          <input
            id="calc-price"
            inputMode="decimal"
            autoComplete="off"
            defaultValue={startPrice}
            aria-describedby="calc-price-hint"
            className={`${field} tabular`}
          />
        </label>
        <label className={fieldLabel}>
          Hours a day it&apos;s free to rent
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
        <label className={fieldLabel}>
          Share of those hours rented
          <select id="calc-occupancy" defaultValue={String(DEFAULT_OCCUPANCY)} className={field}>
            {OCCUPANCY_CHOICES.map((choice) => (
              <option key={choice} value={choice}>
                {choice}%
              </option>
            ))}
          </select>
        </label>
        <p id="calc-price-hint" className="text-small text-ink-subtle md:col-span-2" data-role="hint">
          {range ? priceHint(range, "typical") : ""}
        </p>
      </div>
      <div
        role="group"
        aria-label="Estimated earnings"
        className="flex flex-col gap-4 border-t border-hairline pt-6"
      >
        <div aria-live="polite" className="grid grid-cols-2 gap-4" data-role="result">
          <div>
            <p className="text-small text-ink-subtle">You keep, a day</p>
            <p className="tabular text-title text-ink" data-role="per-day">
              {start ? formatMoney(start.hostPerDay) : ""}
            </p>
          </div>
          <div>
            <p className="text-small text-ink-subtle">You keep, in 30 days</p>
            <p className="tabular text-title text-ink" data-role="per-month">
              {start ? formatMoney(start.hostPerMonth) : ""}
            </p>
          </div>
          <p className="col-span-2 min-h-10 text-small md:min-h-5 text-ink-subtle" data-role="detail">
            {start ? earningsDetail(start) : ""}
          </p>
        </div>
        <p className="text-small text-ink">Occupancy depends on demand; early on it may be low.</p>
      </div>
    </section>
  );
}
