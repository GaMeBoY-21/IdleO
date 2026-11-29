import type { CSSProperties, ReactNode } from "react";
import { GPU_CLASSES } from "../gpus";
import { column, exampleTag, label, largeButton, primaryButton, secondaryButton } from "../ui";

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

/** The volt primary, magnetic under a fine pointer, and the secondary beside it. */
export function Actions({ primary, secondary }: { primary: Action; secondary?: Action }) {
  return (
    <div className="flex flex-wrap items-center gap-2">
      <a href={primary.href} className={`${primaryButton} ${largeButton}`} data-magnetic="">
        {primary.label}
      </a>
      {secondary && (
        <a href={secondary.href} className={`${secondaryButton} ${largeButton}`}>
          {secondary.label}
        </a>
      )}
    </div>
  );
}

/** A section's eyebrow and headline: the headline reveals line by line with motion. */
export function SectionHead({
  id,
  eyebrow,
  title,
  lede,
  className = "",
}: {
  id: string;
  eyebrow: string;
  title: string;
  lede?: ReactNode;
  className?: string;
}) {
  return (
    <div className={`flex flex-col gap-4 ${className}`}>
      <p className={`${label} mk-mono`} data-reveal="">
        {eyebrow}
      </p>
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

/** The opening: a night band over the light field, the headline huge and painted first. */
export function Hero({
  id,
  kicker,
  lines,
  lede,
  actions,
  note,
  aside,
  short = false,
}: {
  id: string;
  kicker: string;
  lines: string[];
  lede: ReactNode;
  actions: ReactNode;
  note: ReactNode;
  /** A product panel beside the words (Rent and Earn); the home page has the field alone. */
  aside?: ReactNode;
  short?: boolean;
}) {
  return (
    <section
      className={`mk-night mk-hero ${short ? "mk-hero-short" : ""}`}
      data-scheme="night"
      data-hero=""
      aria-labelledby={id}
    >
      <div className="mk-art" data-field={aside ? "calm" : "hero"} aria-hidden="true" />
      <div
        className={`${column} grid grid-cols-1 items-end gap-x-6 gap-y-12 xl:grid-cols-12`}
        data-hero-content=""
      >
        <div className={`flex flex-col gap-6 ${aside ? "xl:col-span-6" : "xl:col-span-12"}`}>
          <span
            className="mk-mono mk-enter inline-flex items-center gap-2 self-start rounded-full border border-hairline-strong bg-surface-1 px-4 py-1 text-caption text-ink-muted"
            style={order(0)}
          >
            <span className="mk-dot" />
            {kicker}
          </span>
          <h1 id={id} className={`text-hero md:text-statement ${aside ? "" : "mk-h1"}`}>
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
          <div className="mk-enter text-small text-ink-subtle" style={order(3)}>
            {note}
          </div>
        </div>
        {aside && (
          <div
            className="mk-enter w-full max-w-card justify-self-end xl:col-span-5 xl:col-start-8"
            style={order(2)}
          >
            {aside}
          </div>
        )}
      </div>
      <p className={`${column} mt-12 text-caption text-ink-tertiary`}>
        The points of light are an illustration, not live laptops.
      </p>
    </section>
  );
}

/**
 * Which GPU sizes are online now, from GET /v1/public/availability (src/site/islands/landing.ts). Its place is held, and
 * nothing in it shows, until the figures are real; if they never come, it stays empty.
 */
export function LiveStrip({ apiUrl }: { apiUrl: string | null }) {
  return (
    <section
      aria-label="GPU sizes online now"
      className="border-y border-hairline"
      data-live-strip=""
      data-state="loading"
      data-api={apiUrl ?? ""}
    >
      <div
        className={`${column} flex min-h-16 flex-wrap items-center justify-between gap-x-8 gap-y-2 py-4`}
        aria-live="polite"
      >
        <div className="mk-strip-content flex flex-wrap items-center gap-x-6 gap-y-2">
          <span className="mk-mono text-caption text-ink-subtle">Online now</span>
          {GPU_CLASSES.map((gpu) => (
            <span
              key={gpu.gb}
              className="tabular flex items-center gap-2 text-small"
              data-strip-class={gpu.gb}
            >
              <span className="mk-dot mk-dot-off" data-role="dot" />
              {gpu.gb} GB
              <span className="sr-only" data-role="state" />
            </span>
          ))}
        </div>
        <p className="mk-strip-content mk-mono text-caption text-ink-tertiary" data-role="as-of" />
      </div>
    </section>
  );
}

export interface StoryStep {
  title: string;
  text: ReactNode;
  /** Which of the path's panels this step lights. */
  panel: number;
}

export interface StoryPath {
  id: string;
  eyebrow: string;
  title: string;
  steps: StoryStep[];
  panels: ReactNode[];
}

/**
 * Two paths told by scrolling: each step beside the product panel it lights. As HTML, every step and panel shows; with
 * motion on a wide screen the section pins and scrolling walks through the steps, the panels sliding, scaling and lighting
 * up in step (src/motion/feel.ts).
 */
export function Story({
  id,
  eyebrow,
  title,
  lede,
  paths,
}: {
  id: string;
  eyebrow: string;
  title: string;
  lede?: ReactNode;
  paths: StoryPath[];
}) {
  return (
    <section className="mk-story" data-story="" aria-labelledby={id}>
      <div className={`${column} pt-24 md:pt-32`}>
        <SectionHead id={id} eyebrow={eyebrow} title={title} lede={lede} />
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
              <p className={`${label} mk-mono`}>{path.eyebrow}</p>
              <h3 className="mt-2 text-title md:text-hero">{path.title}</h3>
              <ol className="mt-8 flex flex-col">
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
                      <h4 className="text-card">{step.title}</h4>
                      <div className="text-body text-ink-subtle">{step.text}</div>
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

const LAYERS = [
  {
    kind: "laptop",
    name: "Laptop",
    text: "The host's own Windows machine. A job never touches its files, folders or accounts.",
  },
  {
    kind: "space",
    name: "Sealed Linux space",
    text: "A separate Linux system just for jobs, kept apart from Windows.",
  },
  {
    kind: "container",
    name: "Container",
    text: "The job runs as a plain user, with every extra power dropped and its system read-only.",
  },
  {
    kind: "firewall",
    name: "Firewall",
    text: "The internet, yes. The host's router, printer and other devices, never.",
  },
  {
    kind: "disk",
    name: "Encrypted scratch disk",
    text: "A fresh disk for every job, with a key that exists only while it runs.",
  },
] as const;

/**
 * The sandbox as an exploded view: the five layers apart, each named in plain words. With motion the section pins and the
 * layers part in 3D as you scroll, then close back together.
 */
export function Sandbox({
  id,
  eyebrow,
  title,
  lede,
  note,
}: {
  id: string;
  eyebrow: string;
  title: string;
  lede?: ReactNode;
  note: ReactNode;
}) {
  return (
    <section className="mk-sandbox" data-sandbox="" aria-labelledby={id}>
      <div
        className={`mk-sandbox-sticky ${column} grid grid-cols-1 items-center gap-x-6 gap-y-10 py-24 md:grid-cols-12 md:py-32`}
      >
        <div className="flex flex-col gap-8 md:col-span-5">
          <SectionHead id={id} eyebrow={eyebrow} title={title} lede={lede} />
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
                className="mk-layer absolute inset-0 flex items-end rounded-panel border border-hairline-strong bg-surface-2 p-4 text-caption text-ink-subtle"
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
 * The GPU sizes and what an hour costs, filled after the page has painted by the pricing script (src/site/islands/
 * prices.ts): live across the hosts online, or "typical", and said to be so. Every card is at its final size while it
 * waits.
 */
export function PriceCards({ id, apiUrl, title }: { id: string; apiUrl: string | null; title: string }) {
  return (
    <section
      className={`${column} py-24 md:py-32`}
      aria-labelledby={id}
      data-live-prices=""
      data-api={apiUrl ?? ""}
    >
      <SectionHead
        id={id}
        eyebrow="Pricing"
        title={title}
        lede="By the minute, in rupees. You see the range before you ask, and set a cap it never passes."
      />
      <ul className="mt-12 grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4" data-reveal="stagger">
        {GPU_CLASSES.map((gpu) => (
          <li
            key={gpu.gb}
            className="mk-panel flex min-h-64 flex-col gap-6 p-6"
            data-class-row={gpu.gb}
            data-state="loading"
            data-cursor="panel"
          >
            <div className="flex items-start justify-between gap-2">
              <p className="tabular text-hero">
                {gpu.gb}
                <span className="text-section text-ink-subtle"> GB</span>
              </p>
              <span data-role="online" className="mt-2 text-caption text-ink-subtle" hidden></span>
            </div>
            <p className="text-small text-ink-subtle">{gpu.cards.slice(0, 3).join(", ")}</p>
            <div className="mt-auto border-t border-hairline pt-4">
              <span
                data-role="skeleton"
                className="skeleton mt-1 block h-6 w-3/5 rounded-control"
                aria-hidden="true"
              />
              <p data-role="price" className="tabular h-6 text-card text-ink" hidden></p>
              <p data-role="kind" className="h-4.5 text-caption text-ink-subtle"></p>
            </div>
          </li>
        ))}
      </ul>
      <div
        className="mt-4 flex min-h-touch items-start justify-between gap-x-2 text-caption text-ink-subtle"
        aria-live="polite"
      >
        <p data-role="status" className="flex-1">
          Looking up today&apos;s prices…
        </p>
        <button
          type="button"
          data-role="retry"
          className="min-h-touch shrink-0 px-2 text-small font-medium text-ink underline underline-offset-4"
          hidden
        >
          Try again
        </button>
      </div>
      <p data-role="credit" className="mt-2 min-h-6 text-body text-ink-subtle"></p>
      <noscript>
        <p className="text-small text-ink-subtle">Today&apos;s prices need JavaScript on this page.</p>
      </noscript>
    </section>
  );
}

/**
 * The host's estimate: a GPU size and the hours a day it's rented, priced at the middle of today's range for that size,
 * at the host's share, over 30 days (src/site/islands/landing.ts). Labelled "Estimate": demand decides the hours.
 */
export function Estimate({
  id,
  apiUrl,
  share,
  calculator,
}: {
  id: string;
  apiUrl: string | null;
  share: number;
  calculator: string;
}) {
  return (
    <section
      className={`${column} py-24 md:py-32`}
      aria-labelledby={id}
      data-estimate=""
      data-api={apiUrl ?? ""}
    >
      <SectionHead
        id={id}
        eyebrow="For hosts"
        title="What could your laptop earn?"
        lede={`Hosts keep ${share}% of what renters pay. Pick a GPU and the hours it's rented.`}
      />
      <div className="mt-12 grid grid-cols-1 gap-4 md:grid-cols-12 md:gap-6">
        <div className="mk-panel flex flex-col gap-8 p-6 md:col-span-5 md:p-8" data-cursor="panel">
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
        </div>
        <div
          className="mk-panel flex flex-col gap-4 p-6 md:col-span-7 md:p-8"
          role="group"
          aria-label="Estimated earnings"
          data-cursor="panel"
        >
          <div className="flex items-center justify-between gap-2">
            <span className="text-small text-ink-subtle">You&apos;d keep, in 30 days</span>
            <span className={exampleTag}>Estimate</span>
          </div>
          <p
            className="tabular min-h-18 text-hero text-live md:text-statement"
            data-role="month"
            aria-live="polite"
          >
            –
          </p>
          <p className="min-h-15 text-small text-ink-subtle" data-role="detail">
            The estimate uses today&apos;s prices, which load once the page has.
          </p>
          <a href={calculator} className="mk-u self-start text-small text-ink">
            Change the price and the share rented
          </a>
        </div>
      </div>
      <noscript>
        <p className="mt-4 text-small text-ink-subtle">The estimate needs JavaScript on this page.</p>
      </noscript>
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
    <section className={`${column} py-24 md:py-32`} aria-labelledby={id}>
      <div className="grid grid-cols-1 items-start gap-x-6 gap-y-12 md:grid-cols-12">
        <div className="flex flex-col gap-8 md:col-span-5">
          <SectionHead
            id={id}
            eyebrow="Developers"
            title="From your terminal, or a notebook."
            lede="The command line and the Python SDK sign in through the web app, upload what a job needs, follow it live and bring back its outputs."
          />
          <div className="flex flex-col gap-2" data-reveal="">
            <p className="text-small text-ink-subtle">
              The command line, built from the project&apos;s repository for now:
            </p>
            <div className="mk-panel flex items-center justify-between gap-4 py-2 pr-2 pl-4">
              <code id="cli-install" className="mk-mono truncate text-small text-ink">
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
        <div className="mk-panel overflow-hidden md:col-span-7" data-cursor="panel" data-reveal="">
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

/** The questions, opening and closing smoothly. */
export function Faq({ id, questions }: { id: string; questions: readonly Question[] }) {
  return (
    <section className={`mk-faq ${column} py-24 md:py-32`} aria-labelledby={id}>
      <div className="grid grid-cols-1 gap-x-6 gap-y-10 md:grid-cols-12">
        <div className="md:col-span-5">
          <SectionHead id={id} eyebrow="Questions" title="Questions" />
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

/** The last word: huge type over a calm, slow version of the hero's light field. */
export function FinalCall({ id, title, actions }: { id: string; title: string; actions: ReactNode }) {
  return (
    <section className="mk-night" data-scheme="night" aria-labelledby={id}>
      <div className="mk-art" data-field="calm" aria-hidden="true" />
      <div
        className={`${column} flex min-h-svh flex-col items-center justify-center gap-10 py-32 text-center`}
      >
        <h2 id={id} className="mk-h1 max-w-content text-hero md:text-statement" data-lines="">
          {title}
        </h2>
        {actions}
      </div>
    </section>
  );
}
