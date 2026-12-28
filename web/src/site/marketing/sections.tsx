import type { CSSProperties, ReactNode } from "react";
import { formatMoney } from "@/lib/money";
import { estimateDetail, estimateFor } from "../estimate";
import { GPU_CLASSES } from "../gpus";
import { CONTACT } from "../paths";
import type { HourlyRange } from "../pricing";
import { column, exampleTag, largeButton, link, panel, primaryButton, secondaryButton } from "../ui";

/**
 * The marketing pages' sections (web/DESIGN.md "The website"), shared by the home page, Rent and Earn. Each is whole as
 * plain HTML in the browser's own scroll; the pages' small scripts fill in the live figures, and the home page's hero
 * alone moves (src/motion/).
 */

/** The index a bar of a chart takes, for its place. */
export const order = (index: number) => ({ "--i": index }) as CSSProperties;

/** A section of a marketing page: 96 px above and below on a laptop, a hairline between one and the next. */
export const section = `${column} mk-section`;

export interface Action {
  href: string;
  label: string;
}

/** The volt primary and the secondary beside it. */
export function Actions({ primary, secondary }: { primary: Action; secondary?: Action }) {
  return (
    <div className="flex flex-wrap items-center gap-2">
      <a href={primary.href} className={`${primaryButton} ${largeButton}`}>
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

/** A section's headline and at most one short line under it. */
export function SectionHead({ id, title, lede }: { id: string; title: string; lede?: ReactNode }) {
  return (
    <div className="flex flex-col gap-2">
      <h2 id={id} className="mk-h2 text-title text-ink md:text-hero">
        {title}
      </h2>
      {lede && <p className="max-w-lede text-card font-regular text-ink-subtle">{lede}</p>}
    </div>
  );
}

/** The opening of a marketing page: who it's for, the headline, one line, the way in; and its picture beside them. */
export function Hero({
  id,
  kicker,
  title,
  lede,
  actions,
  note,
  children,
}: {
  id: string;
  kicker: string;
  title: string;
  lede: ReactNode;
  actions: ReactNode;
  note?: ReactNode;
  children?: ReactNode;
}) {
  return (
    <section className={`${column} mk-hero`} aria-labelledby={id}>
      <div className="flex flex-col items-start gap-6">
        <Kicker>{kicker}</Kicker>
        <h1 id={id} className="mk-h1">
          {title}
        </h1>
        <p className="max-w-lede text-lede text-ink-muted">{lede}</p>
        {actions}
        {note && <p className="max-w-lede text-small text-ink-subtle">{note}</p>}
      </div>
      {children}
    </section>
  );
}

export function Kicker({ children }: { children: ReactNode }) {
  return (
    <p className="flex items-center gap-2 text-small font-medium text-ink-muted">
      <span className="mk-dot" />
      {children}
    </p>
  );
}

export interface Step {
  title: string;
  text: ReactNode;
  panel: ReactNode;
}

/** How it works, in three steps side by side, each over the screen of the product it happens on. */
export function Steps({ id, title, steps }: { id: string; title: string; steps: Step[] }) {
  return (
    <section className={section} aria-labelledby={id}>
      <SectionHead id={id} title={title} />
      <ol className="mk-steps">
        {steps.map((step, index) => (
          <li key={step.title}>
            <h3 className="flex items-baseline gap-2 text-card text-ink">
              <span className="tabular text-small text-ink-subtle">{index + 1}</span>
              {step.title}
            </h3>
            <p className="text-body text-ink-subtle">{step.text}</p>
            {step.panel}
          </li>
        ))}
      </ol>
    </section>
  );
}

function Layer({ name, text }: { name: string; text: string }) {
  return (
    <p className="seal-name">
      <span className="font-medium text-ink">{name}</span> <span className="text-ink-subtle">{text}</span>
    </p>
  );
}

/**
 * What keeps a job in, as one still drawing of boxes inside boxes: the laptop, the Linux space, the container and in
 * it the job with its own disk; and the firewall every connection leaves through. All of it is text.
 */
export function Sandbox({
  id,
  title,
  note,
  after,
  hosting = false,
}: {
  id: string;
  title: string;
  note: ReactNode;
  after?: ReactNode;
  /** Told to a host, whose own Windows and home it is. */
  hosting?: boolean;
}) {
  return (
    <section className={section} aria-labelledby={id}>
      <SectionHead id={id} title={title} lede={note} />
      <div className="seal text-small">
        <div className="seal-box">
          <Layer
            name={hosting ? "Your laptop" : "Laptop"}
            text="None of its folders are shared with the job."
          />
          <div className="seal-box">
            <Layer
              name="Linux space of its own"
              text={hosting ? "Kept apart from your Windows." : "Kept apart from the host's Windows."}
            />
            <div className="seal-box">
              <Layer name="Container" text="A plain user, with no extra powers." />
              <div className="seal-core">
                <p className="seal-job">{hosting ? "The renter's job" : "Your job"}</p>
                <p className="seal-disk">
                  <span className="font-medium text-ink">Encrypted scratch disk</span>{" "}
                  <span className="text-ink-subtle">A fresh one for every job.</span>
                </p>
              </div>
            </div>
          </div>
        </div>
        <p className="seal-wall">
          <span>Firewall</span>
        </p>
        <ul className="seal-out">
          <li data-open="">
            <span className="font-medium text-ink">The internet</span>
            <span className="text-ink-subtle">Only the sites on the job&apos;s list.</span>
          </li>
          <li>
            <span className="font-medium text-ink">{hosting ? "Your home network" : "The home network"}</span>
            <span className="text-ink-subtle">Blocked.</span>
          </li>
        </ul>
      </div>
      <p className="mt-6 text-small text-ink-subtle">
        No sandbox is perfect. A flaw in Windows, its Linux layer, the NVIDIA driver or our own rules could
        let a job out of it.
      </p>
      {after && <p className="mt-6 text-small">{after}</p>}
    </section>
  );
}

/**
 * The host's estimate: a GPU size and the hours a day it's rented, priced at the middle of that size's range, at the
 * host's share, over 30 days. As built it shows 12 GB for 4 hours at the typical range; the page's script
 * (src/site/islands/landing.ts) works it again for each choice, and at today's live range once it's known. Labelled
 * "Estimate": demand decides the hours.
 */
export function Estimate({
  id,
  apiUrl,
  typical,
  share,
  calculator,
  note,
}: {
  id: string;
  apiUrl: string | null;
  typical: Record<number, HourlyRange>;
  share: number;
  calculator: string;
  note: ReactNode;
}) {
  const first = typical[12] ? estimateFor(typical[12], 4) : null;
  return (
    <section
      className={section}
      aria-labelledby={id}
      data-estimate=""
      data-api={apiUrl ?? ""}
      data-typical={JSON.stringify(typical)}
      data-share={share}
    >
      <SectionHead id={id} title="What a laptop could earn" lede={note} />
      <div className={`${panel} mk-estimate`}>
        <div className="flex flex-col gap-6">
          <fieldset>
            <legend className="mb-2 text-small font-medium">Your GPU&apos;s memory</legend>
            <div className="mk-segment">
              {GPU_CLASSES.map((gpu) => (
                <label key={gpu.gb}>
                  <input
                    type="radio"
                    name="estimate-gpu"
                    value={gpu.gb}
                    defaultChecked={gpu.gb === 12}
                    className="sr-only"
                  />
                  <span className="tabular flex min-h-control cursor-pointer items-center justify-center rounded-tag text-button text-ink-subtle pointer-coarse:min-h-touch">
                    {gpu.gb} GB
                  </span>
                </label>
              ))}
            </div>
          </fieldset>
          <div>
            <label htmlFor="estimate-hours" className="flex justify-between text-small font-medium">
              Hours rented a day
              <output htmlFor="estimate-hours" className="tabular" data-role="hours">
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
            <div className="est-day" aria-hidden="true" data-role="day">
              {Array.from({ length: 24 }, (_, hour) => (
                <span key={hour} data-on={hour >= 20 ? "" : undefined} />
              ))}
            </div>
          </div>
        </div>
        <div className="flex flex-col gap-2">
          <p className="flex items-center gap-2 text-small text-ink-subtle">
            You&apos;d keep, in 30 days <span className={exampleTag}>Estimate</span>
          </p>
          <p className="est-figure tabular text-ink" data-role="month" aria-live="polite">
            {first ? formatMoney(first.hostPerMonth) : ""}
          </p>
          <p className="max-w-lede text-small text-ink-subtle" data-role="detail">
            {first
              ? estimateDetail(first.pricePerHour, "typical", 4, share)
              : "Pick a GPU and the hours it's rented."}
          </p>
          <a href={calculator} className={`${link} mt-2 self-start text-small`}>
            Work it out in full
          </a>
        </div>
      </div>
    </section>
  );
}

/** A line of code as coloured parts: keyword, string, comment or plain. */
type Part = readonly ["k" | "s" | "c" | "", string];

/** What the Python SDK does today: runs the renter's own image, the one service the catalog has a template for. */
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
    ["s", '"custom-image"'],
    ["", ", image=my_image,"],
  ],
  [
    ["", "    inputs={"],
    ["s", '"files"'],
    ["", ": "],
    ["s", '"./my-project"'],
    ["", "},"],
  ],
  [
    ["", "    params={"],
    ["s", '"command"'],
    ["", ": "],
    ["s", '"python train.py"'],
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
  "inline-flex min-h-control items-center rounded-control px-2 text-small text-ink-subtle hover:text-ink pointer-coarse:min-h-touch";

/** Developers: the command line's install line and an SDK example, each with a copy button. */
export function Developers({ id, docs }: { id: string; docs: string }) {
  return (
    <section className={`${section} mk-split`} aria-labelledby={id}>
      <div className="flex flex-col items-start gap-6">
        <SectionHead id={id} title="Or from your terminal" lede="A command line and a Python SDK." />
        <div className="flex w-full flex-col gap-2">
          <p className="text-small text-ink-subtle">Built from our repository, for now:</p>
          <div className={`${panel} flex items-center justify-between gap-2 py-1 pe-1 ps-4`}>
            <code id="cli-install" className="text-small text-ink">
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
        <a href={docs} className={`${link} text-small`}>
          Read the docs
        </a>
      </div>
      <div className={`${panel} overflow-hidden`}>
        <div className="flex items-center justify-between gap-2 border-b border-hairline py-1 pe-1 ps-4">
          <span className="text-small text-ink-subtle">
            <code>train.py</code>
          </span>
          <button type="button" className={copyButton} data-copy="sdk-snippet" aria-label="Copy the example">
            Copy
          </button>
        </div>
        <pre
          className="overflow-x-auto p-4 text-small text-ink-muted"
          // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a wide line scrolls; the keyboard must reach it
          tabIndex={0}
          aria-label="An example in Python: run your own project, follow its log and download its outputs"
        >
          <code id="sdk-snippet">
            {SNIPPET.map((line, index) => [
              ...line.map(([kind, text], part) =>
                kind ? (
                  <span key={`${index}-${part}`} className={COLOURS[kind]}>
                    {text}
                  </span>
                ) : (
                  text
                ),
              ),
              "\n",
            ])}
          </code>
        </pre>
      </div>
    </section>
  );
}

export interface Question {
  question: string;
  answer: string;
}

/** The questions beside a way to ask one of your own, and the page's last word: a line and the way in. */
export function Faq({
  id,
  questions,
  children,
}: {
  id: string;
  questions: readonly Question[];
  children?: ReactNode;
}) {
  return (
    <section className={section} aria-labelledby={id}>
      <div className="mk-split mk-faq">
        <SectionHead
          id={id}
          title="Questions"
          lede={
            <a href={CONTACT} className={link}>
              Ask us something else
            </a>
          }
        />
        <div>
          {questions.map((item) => (
            <details key={item.question}>
              <summary className="flex min-h-touch items-center justify-between gap-6 py-4 text-card text-ink">
                {item.question}
                <span className="mk-plus text-ink-subtle" aria-hidden="true">
                  +
                </span>
              </summary>
              <p className="max-w-prose pb-4 text-body text-ink-subtle">{item.answer}</p>
            </details>
          ))}
        </div>
      </div>
      {children}
    </section>
  );
}

/** The last word on the page: one line, and the way in. */
export function FinalCall({ title, actions }: { title: string; actions: ReactNode }) {
  return (
    <div className="mk-final">
      <h2 className="mk-h2 text-title text-ink md:text-hero">{title}</h2>
      {actions}
    </div>
  );
}
