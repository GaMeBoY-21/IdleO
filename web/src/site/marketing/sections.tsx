import type { CSSProperties, ReactNode } from "react";
import { formatMoney } from "@/lib/money";
import { estimateDetail, estimateFor } from "../estimate";
import { GPU_CLASSES } from "../gpus";
import { CONTACT } from "../paths";
import { typicalPrice, type HourlyRange } from "../pricing";
import { column, exampleTag, link, primaryButton, secondaryButton } from "../ui";
import { CurrencyChoice } from "./countries";

/**
 * The marketing pages' sections (web/DESIGN.md "Marketing expression"), shared by the home page, Rent and Earn. Each is
 * whole as plain HTML: the motion build (src/motion/) only adds the light field, the smooth scroll, the pinned story, the
 * exploded view's movement, the typing and the cursor, and the page's small scripts fill in the live figures.
 */

/** The index a part of the load sequence or of a stack takes, for its delay or its place. */
export const order = (index: number) => ({ "--i": index }) as CSSProperties;

export interface Action {
  href: string;
  label: string;
}

/** The volt primary and the secondary beside it: 48 px, magnetic under a fine pointer, lit where the cursor is. */
export function Actions({ primary, secondary }: { primary: Action; secondary?: Action }) {
  return (
    <div className="flex flex-wrap items-center gap-2">
      <a href={primary.href} className={`${primaryButton} mk-cta`} data-magnetic="">
        {primary.label}
      </a>
      {secondary && (
        <a href={secondary.href} className={`${secondaryButton} mk-cta`} data-magnetic="">
          {secondary.label}
        </a>
      )}
    </div>
  );
}

/** A section's headline, which reveals line by line with motion, and at most one short line under it. */
export function SectionHead({
  id,
  title,
  lede,
  className = "",
}: {
  id: string;
  title: string;
  lede?: ReactNode;
  className?: string;
}) {
  return (
    <div className={`flex flex-col gap-4 ${className}`}>
      <h2 id={id} className="mk-h2 max-w-form text-title text-ink md:text-hero" data-lines="">
        {title}
      </h2>
      {lede && (
        <p className="max-w-lede text-lede text-ink-subtle" data-reveal="">
          {lede}
        </p>
      )}
    </div>
  );
}

/** The opening of Rent and Earn: a night band with the planet beside the headline, huge and painted first. */
export function Hero({
  id,
  kicker,
  lines,
  lede,
  actions,
  note,
}: {
  id: string;
  kicker: string;
  lines: string[];
  lede: ReactNode;
  actions: ReactNode;
  note?: ReactNode;
}) {
  return (
    <section className="mk-night mk-hero" data-scheme="night" data-hero="" aria-labelledby={id}>
      <div className="mk-art" data-field="hero" aria-hidden="true" />
      <div className={`${column} flex flex-col gap-6`} data-hero-content="">
        <span
          className="mk-mono mk-enter inline-flex items-center gap-2 self-start rounded-full border border-hairline-strong bg-surface-1 px-4 py-1 text-caption text-ink-muted"
          style={order(0)}
        >
          <span className="mk-dot" />
          {kicker}
        </span>
        <h1 id={id} className="jr-h1">
          {lines.map((line, index) => (
            <span key={line} className="mk-rise">
              <span style={order(index)}>{line}</span>
            </span>
          ))}
        </h1>
        <p className="mk-enter max-w-lede text-lede text-ink-muted" style={order(1)}>
          {lede}
        </p>
        <div className="mk-enter" style={order(2)}>
          {actions}
        </div>
        {note && (
          <p className="mk-enter text-small text-ink-subtle" style={order(3)}>
            {note}
          </p>
        )}
      </div>
      <FieldNote className={`${column} mt-12 text-caption text-ink-tertiary`} />
    </section>
  );
}

export interface StoryStep {
  title: string;
  /** A few words more, when the panel beside it doesn't say it. */
  text?: ReactNode;
  /** Which of the path's panels this step lights. */
  panel: number;
}

export interface StoryPath {
  id: string;
  steps: StoryStep[];
  panels: ReactNode[];
}

/**
 * A path told by scrolling: each step beside the product panel it lights. As HTML, every step and panel shows; with
 * motion on a wide screen the section pins and scrolling walks through the steps, the panels sliding, scaling and lighting
 * up in step (src/motion/feel.ts).
 */
export function Story({ id, title, paths }: { id: string; title: string; paths: StoryPath[] }) {
  return (
    <section className="mk-story" data-story="" aria-labelledby={id}>
      <div className={`${column} pt-24 md:pt-32`}>
        <SectionHead id={id} title={title} />
      </div>
      <div className="mk-story-sticky">
        <div className="mk-progress" aria-hidden="true">
          <span data-progress="" />
        </div>
        {paths.map((path) => (
          <div
            key={path.id}
            data-path={path.id}
            className={`mk-path ${column} grid grid-cols-1 gap-x-6 gap-y-10 py-16 md:grid-cols-12 md:py-24`}
          >
            <div className="flex flex-col md:col-span-5">
              <ol className="flex flex-col">
                {path.steps.map((step, index) => (
                  <li
                    key={step.title}
                    className="mk-step flex gap-4 py-6"
                    data-step=""
                    data-panel-index={step.panel}
                  >
                    <span className="mk-step-n pt-1">
                      <span className="sr-only">Step </span>
                      {String(index + 1).padStart(2, "0")}
                    </span>
                    <div className="flex flex-col gap-2">
                      <h3 className="text-card">{step.title}</h3>
                      {step.text && <div className="text-body text-ink-subtle">{step.text}</div>}
                    </div>
                  </li>
                ))}
              </ol>
            </div>
            <div className="mk-stage grid grid-cols-1 gap-4 md:col-span-7" data-stage="" data-active="0">
              {path.panels}
            </div>
          </div>
        ))}
      </div>
    </section>
  );
}

/** What's between a renter's job and the laptop it runs on, from the laptop outward, in a few words each. */
export const LAYERS = [
  {
    kind: "laptop",
    name: "Laptop",
    text: "Its files and accounts stay out of reach.",
  },
  {
    kind: "space",
    name: "Sealed Linux space",
    text: "Kept apart from the host's Windows.",
  },
  {
    kind: "container",
    name: "Container",
    text: "A plain user, with no extra powers.",
  },
  {
    kind: "firewall",
    name: "Firewall",
    text: "The internet, yes. The home network, never.",
  },
  {
    kind: "disk",
    name: "Encrypted scratch disk",
    text: "A fresh one for every job.",
  },
] as const;

/**
 * The sandbox as an exploded view: the five layers apart, each named in plain words. With motion the section pins and the
 * layers part in 3D as you scroll, then close back together.
 */
export function Sandbox({ id, title, note }: { id: string; title: string; note: ReactNode }) {
  return (
    <section className="mk-sandbox" data-sandbox="" aria-labelledby={id}>
      <div
        className={`mk-sandbox-sticky ${column} grid grid-cols-1 items-center gap-x-6 gap-y-10 py-24 md:grid-cols-12 md:py-32`}
      >
        <div className="flex flex-col gap-8 md:col-span-5">
          <SectionHead id={id} title={title} />
          <ol className="flex flex-col">
            {[...LAYERS].reverse().map((layer, index) => (
              <li
                key={layer.kind}
                className="flex gap-4 border-t border-hairline py-4"
                data-layer-label={LAYERS.length - 1 - index}
              >
                <span className="mk-step-n pt-1">{String(index + 1).padStart(2, "0")}</span>
                <span className="flex flex-col gap-1">
                  <span className="text-card">{layer.name}</span>
                  <span className="text-small text-ink-subtle">{layer.text}</span>
                </span>
              </li>
            ))}
          </ol>
          <p className="text-small text-ink-subtle">{note}</p>
        </div>
        <div className="mk-stack-view md:col-span-7" aria-hidden="true">
          <div className="mk-stack">
            {LAYERS.map((layer, index) => (
              <div
                key={layer.kind}
                className="mk-layer absolute inset-0 flex items-end rounded-panel border border-hairline-strong bg-surface-2 p-4 text-caption text-ink-muted"
                data-kind={layer.kind}
                data-layer=""
                style={order(index)}
              >
                {layer.name}
              </div>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}

/**
 * The GPU sizes and what an hour costs, as one typographic table: each size's typical range from the price table, as
 * built, and labelled "typical"; the pricing script (src/site/islands/prices.ts) quietly swaps in the live range across
 * the hosts online once the API has it. Nothing here ever waits to be filled.
 */
export function PriceCards({
  id,
  apiUrl,
  typical,
  title,
}: {
  id: string;
  apiUrl: string | null;
  typical: Record<number, HourlyRange>;
  title: string;
}) {
  return (
    <section
      className={`${column} pr py-20 md:py-28`}
      aria-labelledby={id}
      data-live-prices=""
      data-api={apiUrl ?? ""}
    >
      <SectionHead id={id} title={title} lede="An hour's price, charged by the minute." />
      <ul className="pr-rows mt-16" data-reveal="stagger">
        {GPU_CLASSES.map((gpu) => (
          <li key={gpu.gb} className="pr-row" data-class-row={gpu.gb} data-cursor="panel">
            <span className="pr-gb tabular">
              {gpu.gb}
              <small> GB</small>
            </span>
            <span className="pr-cards text-small text-ink-subtle">{gpu.cards[0]}</span>
            <span className="pr-price tabular" data-role="price">
              {typicalPrice(typical, gpu.gb)}
            </span>
            <span className="pr-kind mk-mono text-caption text-ink-subtle">
              <span data-role="kind">Typical</span>
              <span data-role="online" hidden></span>
            </span>
          </li>
        ))}
      </ul>
      <div className="mt-6 flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
        <p className="text-small text-ink-subtle" data-role="status" aria-live="polite">
          Typical prices, from our price table.
        </p>
        <CurrencyChoice typical={typical} />
      </div>
      <p data-role="credit" className="mt-2 min-h-6 text-body text-ink-subtle"></p>
    </section>
  );
}

/**
 * The host's estimate: a GPU size and the hours a day it's rented, priced at the middle of that size's range, at the
 * host's share, over 30 days. As built it shows 12 GB for 4 hours at the typical range; the page's script
 * (src/site/islands/landing.ts) rolls it to each choice, and to today's live range once it's known. Labelled "Estimate":
 * demand decides the hours. The day's 24 hours stand beside it, the ones rented lit.
 */
export function Estimate({
  id,
  apiUrl,
  typical,
  share,
  calculator,
}: {
  id: string;
  apiUrl: string | null;
  typical: Record<number, HourlyRange>;
  share: number;
  calculator: string;
}) {
  const first = typical[12] ? estimateFor(typical[12], 4) : null;
  return (
    <section
      className={`${column} est py-20 md:py-28`}
      aria-labelledby={id}
      data-estimate=""
      data-api={apiUrl ?? ""}
      data-typical={JSON.stringify(typical)}
      data-share={share}
    >
      <div className="grid grid-cols-1 gap-x-6 gap-y-12 md:grid-cols-12">
        <div className="flex flex-col gap-6 md:col-span-7">
          <SectionHead id={id} title="What could your laptop earn?" />
          <div className="flex items-center gap-2 text-small text-ink-subtle" data-reveal="">
            You&apos;d keep, in 30 days <span className={exampleTag}>Estimate</span>
          </div>
          <p className="est-figure tabular text-live" data-role="month" aria-live="polite">
            {first ? formatMoney(first.hostPerMonth) : ""}
          </p>
          <p className="max-w-lede text-small text-ink-subtle" data-role="detail">
            {first
              ? estimateDetail(first.pricePerHour, "typical", 4, share)
              : "Pick a GPU and the hours it's rented."}
          </p>
          <a href={calculator} className="mk-u self-start text-small text-ink">
            Work it out in full
          </a>
        </div>
        <div className="mk-panel flex flex-col gap-8 self-end p-6 md:col-span-5 md:p-8" data-cursor="panel">
          <fieldset className="flex flex-col gap-2">
            <legend className="mb-2 text-small font-medium">Your GPU&apos;s memory</legend>
            <div className="grid grid-cols-4 gap-1 rounded-control border border-hairline bg-surface-1 p-1">
              {GPU_CLASSES.map((gpu) => (
                <label key={gpu.gb} className="mk-segment">
                  <input
                    type="radio"
                    name="estimate-gpu"
                    value={gpu.gb}
                    defaultChecked={gpu.gb === 12}
                    className="sr-only"
                  />
                  <span className="tabular flex min-h-control cursor-pointer items-center justify-center rounded-tag border border-transparent text-button text-ink-subtle pointer-coarse:min-h-touch">
                    {gpu.gb} GB
                  </span>
                </label>
              ))}
            </div>
          </fieldset>
          <div className="flex flex-col gap-2">
            <label
              htmlFor="estimate-hours"
              className="flex items-baseline justify-between text-small font-medium"
            >
              Hours rented a day
              <output htmlFor="estimate-hours" className="tabular text-card" data-role="hours">
                4
              </output>
            </label>
            <input
              id="estimate-hours"
              type="range"
              min={1}
              max={24}
              step={1}
              defaultValue={4}
              className="mk-range min-h-touch"
            />
          </div>
          <div className="est-day" aria-hidden="true" data-role="day">
            {Array.from({ length: 24 }, (_, hour) => (
              <span key={hour} data-on={hour >= 20 ? "" : undefined} />
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}

/** A line of code as coloured parts: keyword, string, comment or plain. */
type Part = readonly ["k" | "s" | "c" | "", string];

const SNIPPET: Part[][] = [
  [
    ["k", "from"],
    ["", " idleo "],
    ["k", "import"],
    ["", " Client"],
  ],
  [],
  [["", "client = Client()"]],
  [["", "session = client.sessions.run("]],
  [
    ["", "    "],
    ["s", '"fine-tune-qlora"'],
    ["", ","],
  ],
  [
    ["", "    inputs={"],
    ["s", '"model"'],
    ["", ": "],
    ["s", '"./my-model"'],
    ["", ", "],
    ["s", '"data"'],
    ["", ": "],
    ["s", '"./train.jsonl"'],
    ["", "},"],
  ],
  [
    ["", "    max_spend_paise=200_00,  "],
    ["c", "# ₹200"],
  ],
  [["", ")"]],
  [
    ["k", "for"],
    ["", " line "],
    ["k", "in"],
    ["", " session.logs(follow="],
    ["k", "True"],
    ["", "):"],
  ],
  [["", "    print(line)"]],
  [
    ["", "session.outputs.download("],
    ["s", '"./out"'],
    ["", ")"],
  ],
];

/** A keyword in volt, a string in ink, a comment quiet. */
const COLOURS = { k: "text-live", s: "text-ink", c: "text-ink-tertiary" } as const;

const copyButton =
  "inline-flex min-h-control items-center rounded-control border border-hairline px-2 text-caption text-ink-subtle hover:text-ink pointer-coarse:min-h-touch";

/** Developers: the command line's install line and an SDK example that types itself in, each with a copy button. */
export function Developers({ id, docs }: { id: string; docs: string }) {
  return (
    <section className={`${column} dev py-20 md:py-28`} aria-labelledby={id}>
      <div className="grid grid-cols-1 items-center gap-x-6 gap-y-12 md:grid-cols-12">
        <div className="flex flex-col gap-8 md:order-last md:col-span-4">
          <SectionHead id={id} title="Or from your terminal." lede="A command line and a Python SDK." />
          <div className="flex flex-col gap-2" data-reveal="">
            <p className="text-small text-ink-subtle">Built from our repository, for now:</p>
            <div className="mk-panel flex items-center justify-between gap-4 py-2 pe-2 ps-4">
              <code id="cli-install" className="mk-mono text-small text-ink">
                cd cli &amp;&amp; cargo install --path .
              </code>
              <button
                type="button"
                className={copyButton}
                data-copy="cli-install"
                aria-label="Copy the install command"
              >
                Copy
              </button>
            </div>
          </div>
          <a href={docs} className="mk-u self-start text-small text-ink" data-reveal="">
            Read the docs
          </a>
        </div>
        <div className="dev-code mk-panel overflow-hidden md:col-span-8" data-cursor="panel" data-reveal="">
          <div className="flex items-center justify-between gap-2 border-b border-hairline px-4 py-2">
            <span className="mk-mono text-caption text-ink-subtle">train.py</span>
            <span className="flex items-center gap-2">
              <span className={exampleTag}>Example</span>
              <button
                type="button"
                className={copyButton}
                data-copy="sdk-snippet"
                aria-label="Copy the example"
              >
                Copy
              </button>
            </span>
          </div>
          <pre
            className="mk-code h-code overflow-x-auto p-6"
            data-type=""
            // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a wide line scrolls; the keyboard must reach it
            tabIndex={0}
            aria-label="An example in Python: run a fine-tune, follow its log and download its outputs"
          >
            <code id="sdk-snippet">
              {SNIPPET.map((line, index) => (
                <span key={index} className="mk-code-line">
                  {line.map(([kind, text], part) =>
                    kind ? (
                      <span key={part} className={COLOURS[kind]}>
                        {text}
                      </span>
                    ) : (
                      text
                    ),
                  )}
                </span>
              ))}
            </code>
          </pre>
        </div>
      </div>
    </section>
  );
}

export interface Question {
  question: string;
  answer: string;
}

/** The questions, opening and closing smoothly, beside a way to ask one of your own that stays in view. */
export function Faq({ id, questions }: { id: string; questions: readonly Question[] }) {
  return (
    <section className={`mk-faq ${column} py-20 md:py-28`} aria-labelledby={id}>
      <div className="grid grid-cols-1 gap-x-6 gap-y-10 md:grid-cols-12">
        <div className="faq-aside md:col-span-5">
          <SectionHead id={id} title="Questions" />
          <a href={CONTACT} className="mk-u mt-6 inline-block text-body text-ink" data-reveal="">
            Ask us something else
          </a>
        </div>
        <div className="border-t border-hairline md:col-span-7" data-reveal="stagger">
          {questions.map((item) => (
            <details key={item.question}>
              <summary className="flex min-h-touch items-center justify-between gap-6 py-6 text-card">
                {item.question}
                <span className="mk-plus text-ink-subtle" aria-hidden="true">
                  +
                </span>
              </summary>
              <p className="max-w-prose pb-6 text-body text-ink-subtle">{item.answer}</p>
            </details>
          ))}
        </div>
      </div>
    </section>
  );
}

/**
 * The last word, on the left, its letters lighting under the cursor (src/motion/feel.ts, the one place they do), beside
 * a calm Earth: the home page's journey at rest (`stop`), or a calm light field of its own on Rent and Earn.
 */
export function FinalCall({
  id,
  title,
  actions,
  stop,
}: {
  id: string;
  title: string;
  actions: ReactNode;
  stop?: string;
}) {
  return (
    <section
      className={stop ? "fin" : "mk-night fin"}
      data-scheme="night"
      data-stop={stop}
      aria-labelledby={id}
    >
      {!stop && <div className="mk-art" data-field="calm" aria-hidden="true" />}
      <div className={`${column} fin-frame`}>
        <h2 id={id} className="fin-h2" data-lit="">
          {title}
        </h2>
        {actions}
      </div>
    </section>
  );
}

/**
 * Under every light field: what its points are, and whose data spreads them (GeoNames, whose licence asks for the credit;
 * ADR 0063).
 */
export function FieldNote({ className }: { className: string }) {
  return (
    <p className={className}>
      The lights are an illustration, not live laptops. Places:{" "}
      <a className={link} href="https://www.geonames.org/">
        GeoNames
      </a>
      , CC BY 4.0.
    </p>
  );
}
