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
import { HOST_QUESTIONS as FAQ } from "../host-questions";
import { HOST_PATH, HOST_SHARE } from "../marketing/content";
import { CurrencyChoice, OpenCountries } from "../marketing/countries";
import { EarningsPanel } from "../marketing/panels";
import { Actions, Faq, FinalCall, Hero, Sandbox, SectionHead, Story } from "../marketing/sections";
import { DOCS, type EntryLinks } from "../paths";
import { column, largeButton, link, primaryButton, secondaryButton } from "../ui";

/** What hosting will have when it opens (ADR 0029), beside the sandbox's layers, which are still being finished and tested
 * on real laptops: the host stays in charge. */
const SAFETY = [
  {
    title: "Take it back any time",
    text: "You'll pause when you want your machine, for a few hours or until you resume, and remove it whenever you like.",
  },
  {
    title: "A 2-minute stop",
    text: "Work will run on a short lease, renewed every 30 seconds. If your machine and our servers lose touch, it will stop within two minutes.",
  },
] as const;

const REQUIREMENTS = [
  "Windows 10 or 11",
  "An NVIDIA RTX graphics card",
  "Plugged in, with an internet connection that stays on",
  "Some free disk: you choose how much to keep for yourself",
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
        short
        kicker="For hosts"
        lines={["Earn with", "your GPU."]}
        lede={`If you have a gaming laptop or desktop with an NVIDIA RTX card, you can rent it out by the minute while you aren't using it. You set the price and keep ${HOST_SHARE}% of what renters pay. Payouts start with the paid pilot; until then earnings are counted but not paid out.`}
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <a href={links.startHosting} className={`${primaryButton} ${largeButton}`} data-magnetic="">
              Start hosting
            </a>
            <WindowsDownload apiUrl={apiUrl} />
          </div>
        }
        note="Hosting opens after our safety tests on real Windows laptops."
        aside={<EarningsPanel />}
      />
      <Story
        id="how"
        eyebrow="Hosting"
        title="How it works"
        lede="Four steps from a laptop that sits idle to one that earns."
        paths={[HOST_PATH]}
      />
      <Sandbox
        id="safety"
        eyebrow="Safety"
        title="How hosting will keep you safe"
        lede="Hosting opens after our safety tests on real Windows laptops. These are the protections it will have: five layers between a renter's job and your laptop."
        note={
          <>
            Renters never see who you are, and you never see who rented your machine.{" "}
            <a href={`${DOCS}hosting/`} className={link}>
              The host guide
            </a>
          </>
        }
      />
      <section className={`${column} pb-24 md:pb-32`} aria-labelledby="always">
        <h2 id="always" className="sr-only">
          What stays yours
        </h2>
        <ul className="grid grid-cols-1 gap-4 md:grid-cols-2" data-reveal="stagger">
          {SAFETY.map((item) => (
            <li key={item.title} className="mk-panel flex flex-col gap-2 p-6" data-cursor="panel">
              <h3 className="text-card">{item.title}</h3>
              <p className="text-body text-ink-subtle">{item.text}</p>
            </li>
          ))}
        </ul>
      </section>

      <section className={`${column} pb-24 md:pb-32`} aria-labelledby="requirements">
        <SectionHead id="requirements" eyebrow="Before you start" title="What you need" />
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
          <p className="text-eyebrow text-ink-subtle mk-mono" data-reveal="">
            Estimate
          </p>
          <h2 id="calculator" className="mk-h2 max-w-form text-title text-ink md:text-hero" data-lines="">
            What could it earn?
          </h2>
          <p className="max-w-lede text-lede text-ink-subtle" data-reveal="">
            Hours free a day × your price × the share of those hours that get rented × {HOST_SHARE}%. Change
            any of them.
          </p>
          <CurrencyChoice typical={typical} />
        </div>
        <div className="mt-12 grid grid-cols-1 gap-4 md:grid-cols-12 md:gap-6">
          <div className="mk-panel grid grid-cols-1 gap-4 p-6 md:col-span-5 md:p-8" data-cursor="panel">
            <label className="block text-small font-medium">
              Your GPU's memory
              <select id="calc-class" defaultValue="12" className={field}>
                {GPU_CLASSES.map((gpu) => (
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
              Hours a day your machine is free to rent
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
      <Faq id="faq" questions={FAQ} />
      <FinalCall
        id="final"
        title="Put your laptop's idle hours to work."
        actions={<Actions primary={{ href: links.startHosting, label: "Start hosting" }} />}
      />
    </div>
  );
}
