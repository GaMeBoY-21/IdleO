import { COMMISSION_PERCENT } from "@/lib/hosting";
import { formatMoney } from "@/lib/money";
import { cn } from "@/lib/cn";
import { exampleTag } from "../ui";
import { order } from "./sections";

/**
 * The product, drawn as it looks in the app (web/DESIGN.md "Marketing expression"): the booking form, the session screen,
 * its results, and the host's setup, price and earnings. Each is a picture with an "Example" tag and a label for screen
 * readers; no figure in them is real, and none pretends to be.
 */
export const panel = "mk-panel flex flex-col gap-4 p-4 text-ink md:p-6";

function Head({ title, live }: { title: string; live?: string }) {
  return (
    <div className="flex items-center justify-between gap-2">
      {live ? (
        <span className="flex items-center gap-2 text-caption text-ink">
          <span className="mk-dot" />
          {live}
        </span>
      ) : (
        <span className="text-card">{title}</span>
      )}
      <span className={exampleTag}>Example</span>
    </div>
  );
}

/** A figure on a panel; with `tick`, its paise count up to it and on, a few at a time, while it's in view (motion only). */
/** One figure: words, or `money` in paise, which the page writes in the visitor's currency once it knows it (ADR 0066). */
function Figure({
  name,
  wide,
  ...figure
}: { name: string; wide?: boolean } & ({ value: string } | { money: number; tick?: boolean })) {
  const money = "money" in figure ? figure.money : undefined;
  return (
    <div className={cn("rounded-card border border-hairline bg-surface-2 p-4", wide && "col-span-2")}>
      <span className="block text-caption text-ink-subtle">{name}</span>
      <span
        className="tabular text-section"
        data-money={money}
        data-tick={"money" in figure && figure.tick ? money : undefined}
      >
        {"money" in figure ? formatMoney(figure.money) : figure.value}
      </span>
    </div>
  );
}

/** The booking form: what to run, the GPU memory, and the request. */
export function BookingPanel() {
  return (
    <div
      role="img"
      aria-label="An example of the booking form: fine-tune a model chosen, 12 GB of GPU memory, and the request button"
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="What do you want to run?" />
      <div className="flex flex-col gap-2" data-focus="choose">
        {(
          [
            ["1", "Fine-tune a model", "Your model and examples", true],
            ["2", "Run your code", "Your folder, our GPU", false],
          ] as const
        ).map(([n, name, hint, chosen]) => (
          <div
            key={n}
            className={cn(
              "flex items-center gap-4 rounded-card border px-4 py-4",
              chosen ? "border-hairline-tertiary bg-surface-3" : "border-hairline bg-surface-1",
            )}
          >
            <span className="mk-mono flex size-9 items-center justify-center rounded-control border border-hairline bg-surface-4 text-caption text-ink-muted">
              {n}
            </span>
            <span className="flex flex-1 flex-col">
              <span className="text-card">{name}</span>
              <span className="text-small text-ink-subtle">{hint}</span>
            </span>
            {chosen && <span className="mk-dot" />}
          </div>
        ))}
      </div>
      <div className="grid grid-cols-4 gap-1 rounded-control border border-hairline bg-surface-1 p-1 text-small">
        {[8, 12, 16, 24].map((gb) => (
          <span
            key={gb}
            className={cn(
              "tabular rounded-tag py-1 text-center",
              gb === 12 ? "bg-surface-4 text-ink" : "text-ink-subtle",
            )}
          >
            {gb} GB
          </span>
        ))}
      </div>
      <div
        className="flex flex-col gap-2 rounded-card border border-hairline bg-surface-2 p-4"
        data-focus="request"
      >
        <span className="flex items-center justify-between gap-2 text-small">
          <span className="text-ink-subtle">Best free GPU</span>
          <span>RTX 4080 Laptop</span>
        </span>
        <span className="inline-flex min-h-10 items-center justify-center rounded-control bg-volt text-button text-on-volt">
          Request a GPU
        </span>
      </div>
    </div>
  );
}

/** The loss curve on the session screen, as a share of its height; the last bar is the one still to come. */
const CURVE = [96, 82, 70, 61, 55, 50, 46, 43, 41, 39, 38, 37, 36] as const;
const LOG = [
  ["step 1800", "loss 0.421"],
  ["step 1820", "loss 0.417"],
  ["step 1840", "loss 0.412"],
  ["step 1860", "loss 0.409"],
  ["checkpoint", "saved"],
  ["step 1880", "loss 0.405"],
] as const;

/** The session screen while it runs: time, cost against the cap, the loss and the log. */
export function SessionPanel() {
  return (
    <div
      role="img"
      aria-label="An example of a running session: a fine-tune on a laptop RTX GPU, its time, cost so far against the cap, the training loss and the log"
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="" live="Running · epoch 4 of 5" />
      <div>
        <span className="block text-section">Fine-tune your model</span>
        <span className="text-small text-ink-subtle">RTX 4080 Laptop · 12 GB</span>
      </div>
      <div
        className="grid h-hero-chart grid-cols-14 items-end gap-1 rounded-card border border-hairline bg-canvas p-4"
        data-alive="bars"
      >
        {CURVE.map((height, index) => (
          <span
            key={index}
            className={`rounded-tag ${index === CURVE.length - 1 ? "bg-live" : "bg-hairline-tertiary"}`}
            style={{ height: `${height}%`, ...order(index) }}
          />
        ))}
        <span className="rounded-tag bg-hairline" style={{ height: "8%" }} />
      </div>
      <div className="grid grid-cols-3 gap-2">
        <Figure name="Time" value="1:24:10" />
        <Figure name="Spent" money={986} tick />
        <Figure name="Cap" money={5000} />
      </div>
      <div className="mk-mono h-18 overflow-hidden rounded-card border border-hairline bg-canvas px-4 text-caption text-ink-subtle">
        <div className="flex flex-col gap-1 py-4" data-alive="log">
          {LOG.map(([left, right]) => (
            <span key={left} className="flex justify-between gap-4">
              <span>{left}</span>
              <span className="text-ink-muted">{right}</span>
            </span>
          ))}
        </div>
      </div>
    </div>
  );
}

/** A finished session: its outputs and the charge. */
export function ResultsPanel() {
  return (
    <div
      role="img"
      aria-label="An example of a finished session: three output files to download and what it was charged"
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="" live="Done · settled" />
      <span className="text-section">Your outputs</span>
      <ul className="grid grid-cols-1 gap-px overflow-hidden rounded-card border border-hairline bg-hairline">
        {(
          [
            ["adapter_model.safetensors", "48.2 MB"],
            ["training_log.csv", "212 KB"],
            ["result.json", "1 KB"],
          ] as const
        ).map(([name, size], index) => (
          <li
            key={name}
            className="flex items-center justify-between gap-4 bg-surface-1 px-4 py-2 text-small"
          >
            <span className="mk-mono truncate">{name}</span>
            <span className="flex shrink-0 items-center gap-4">
              <span className="tabular text-ink-subtle">{size}</span>
              <span
                className={cn(
                  "rounded-control border px-2 text-caption",
                  index === 0 ? "border-volt text-ink" : "border-hairline text-ink-subtle",
                )}
              >
                Download
              </span>
            </span>
          </li>
        ))}
      </ul>
      <div className="grid grid-cols-2 gap-2">
        <Figure name="Ran" value="1 h 26 min" />
        <Figure name="Charged" money={1012} />
      </div>
    </div>
  );
}

/** The Windows app's check that a laptop can host. */
export function SetupPanel() {
  return (
    <div
      role="img"
      aria-label="An example of the Windows app's check: Windows, the RTX card, virtualization and the sandbox, each ready"
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="Can this laptop host?" />
      <ul className="flex flex-col gap-2">
        {(
          [
            ["Windows 11", "Ready"],
            ["NVIDIA RTX 4060 Laptop · 8 GB", "Ready"],
            ["Virtualization", "On"],
            ["The sandbox", "Ready"],
          ] as const
        ).map(([name, state]) => (
          <li
            key={name}
            className="flex items-center justify-between gap-4 rounded-card border border-hairline bg-surface-1 px-4 py-4 text-small"
          >
            <span>{name}</span>
            <span className="flex items-center gap-2 text-ink-muted">
              <span className="mk-dot" />
              {state}
            </span>
          </li>
        ))}
      </ul>
      <span className="inline-flex min-h-10 items-center justify-center rounded-control bg-volt text-button text-on-volt">
        Link this laptop
      </span>
    </div>
  );
}

/** The price a host sets, and what they keep of it. */
export function PricePanel() {
  const price = 900;
  return (
    <div
      role="img"
      aria-label={`An example of setting a price by the hour, of which the host keeps ${100 - COMMISSION_PERCENT}%, and pausing while they play`}
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="Your price" />
      <div className="flex items-end justify-between gap-4 rounded-card border border-hairline bg-surface-2 p-4">
        <span>
          <span className="tabular block text-title" data-money={price}>
            {formatMoney(price)}
          </span>
          <span className="text-small text-ink-subtle">an hour, charged by the minute</span>
        </span>
        <span className="text-end">
          <span
            className="tabular block text-section text-live"
            data-money={(price * (100 - COMMISSION_PERCENT)) / 100}
          >
            {formatMoney((price * (100 - COMMISSION_PERCENT)) / 100)}
          </span>
          <span className="text-small text-ink-subtle">you keep, {100 - COMMISSION_PERCENT}%</span>
        </span>
      </div>
      <div className="flex items-center justify-between gap-4 rounded-card border border-hairline bg-surface-1 px-4 py-4 text-small">
        <span>Pause while I play</span>
        <span className="flex h-6 w-10 items-center justify-end rounded-full bg-volt p-1">
          <span className="size-4 rounded-full bg-on-volt" />
        </span>
      </div>
      <p className="text-caption text-ink-tertiary">Change it any time. Renters see it before they ask.</p>
    </div>
  );
}

/** The host's earnings card: a week of days, as tall as each day's share of the busiest. */
const WEEK = [30, 8, 55, 80, 25, 12, 64] as const;
const DAYS = ["M", "T", "W", "T", "F", "S", "S"] as const;

export function EarningsPanel() {
  return (
    <div
      role="img"
      aria-label="An example of the host's earnings card: what this week earned so far, a bar for each day, and the next payout"
      className={panel}
      data-panel=""
      data-cursor="panel"
    >
      <Head title="Earned this week" />
      <span className="tabular text-title text-live" data-tick={128460} data-money={128460}>
        {formatMoney(128460)}
      </span>
      <div className="flex h-chart items-end gap-2" data-alive="bars">
        {WEEK.map((height, index) => (
          <span key={index} className="flex h-full flex-1 flex-col items-center justify-end gap-1">
            <span
              className={`w-full rounded-tag ${index === WEEK.length - 1 ? "bg-live" : "bg-hairline-tertiary"}`}
              style={{ height: `${height}%`, ...order(index) }}
            />
            <span className="text-caption text-ink-subtle">{DAYS[index]}</span>
          </span>
        ))}
      </div>
      <div className="flex items-center justify-between gap-4 rounded-card border border-hairline bg-surface-1 px-4 py-2 text-small">
        <span className="text-ink-subtle">Next payout</span>
        <span>Monday</span>
      </div>
    </div>
  );
}
