import { COMMISSION_PERCENT } from "@/lib/hosting";
import { formatMoney } from "@/lib/money";
import { cn } from "@/lib/cn";
import type { ServiceInfo } from "../context";
import { GPU_CLASSES } from "../gpus";
import { exampleTag, panel as surface } from "../ui";
import { order } from "./sections";

/**
 * The product, drawn as it looks in the app (web/DESIGN.md "The website"): the booking form, the session screen, its
 * results, and the host's setup, price and earnings. Each is a picture with an "Example" tag and a label for screen
 * readers; no figure in them is real, and none pretends to be.
 */
const panel = `${surface} mk-panel flex flex-col gap-4 p-4`;
const row = "flex items-center justify-between gap-4 text-small";

function Head({ title, live }: { title: string; live?: boolean }) {
  return (
    <div className="flex items-center justify-between gap-2">
      <span className="flex items-center gap-2 text-small font-medium text-ink">
        {live && <span className="mk-dot" />}
        {title}
      </span>
      <span className={exampleTag}>Example</span>
    </div>
  );
}

/** One figure: words, or `money` in paise, which the page writes in the visitor's currency once it knows it (ADR 0066). */
function Figure({ name, ...figure }: { name: string } & ({ value: string } | { money: number })) {
  const money = "money" in figure ? figure.money : undefined;
  return (
    <div>
      <span className="block text-caption text-ink-subtle">{name}</span>
      <span className="tabular text-card" data-money={money}>
        {"money" in figure ? formatMoney(figure.money) : figure.value}
      </span>
    </div>
  );
}

/** The panel's one button, drawn: nothing to press in a picture, so not in volt, which is the page's own way in. */
function Pressed({ children }: { children: string }) {
  return (
    <span className="mt-auto flex min-h-9 items-center justify-center rounded-control border border-hairline-strong bg-surface-3 text-button">
      {children}
    </span>
  );
}

/** The booking form: what to run (from the catalog, what's open first), the GPU memory, and the request. */
export function BookingPanel({ services }: { services: ServiceInfo[] }) {
  const [chosen, ...others] = [...services].sort((a, b) => Number(b.open) - Number(a.open));
  return (
    <div
      role="img"
      aria-label="An example of the booking form: your own code chosen, 12 GB of GPU memory, a spending cap and the request button"
      className={panel}
    >
      <Head title="What do you want to run?" />
      <div className="flex flex-col gap-2 text-small">
        {[chosen, ...others].map(
          (service, index) =>
            service && (
              <span
                key={service.id}
                className={cn(
                  "flex min-h-9 items-center justify-between rounded-control border px-4",
                  index === 0
                    ? "border-hairline-tertiary bg-surface-3 text-ink"
                    : "border-hairline text-ink-subtle",
                )}
              >
                {service.name}
                {!service.open && <span className="text-caption">Not open yet</span>}
              </span>
            ),
        )}
      </div>
      <div className="flex flex-col gap-2 text-small">
        <span className="text-ink-subtle">GPU memory</span>
        <div className="flex gap-1 rounded-control border border-hairline p-1">
          {GPU_CLASSES.map(({ gb }) => (
            <span
              key={gb}
              className={cn(
                "tabular flex-1 rounded-tag py-1 text-center",
                gb === 12 ? "bg-surface-4 text-ink" : "text-ink-subtle",
              )}
            >
              {gb} GB
            </span>
          ))}
        </div>
      </div>
      <span className={row}>
        <span className="text-ink-subtle">Best free GPU</span>
        <span>RTX 4080 Laptop</span>
      </span>
      <span className={row}>
        <span className="text-ink-subtle">Spending cap</span>
        <span className="tabular" data-money={5000}>
          {formatMoney(5000)}
        </span>
      </span>
      <Pressed>Request a GPU</Pressed>
    </div>
  );
}

/** The loss curve on the session screen, as a share of its height; the last bar is the one still to come. */
const CURVE = [96, 82, 70, 61, 55, 50, 46, 43, 41, 39, 38, 37, 36] as const;
const LOG = [
  ["step 1840", "loss 0.412"],
  ["step 1860", "loss 0.409"],
  ["checkpoint", "saved"],
] as const;

/** The session screen while it runs: time, cost against the cap, the loss and the log. */
export function SessionPanel() {
  return (
    <div
      role="img"
      aria-label="An example of a running session: a training script on a laptop RTX GPU, its time, cost so far against the cap, the training loss and the log"
      className={panel}
    >
      <Head title="Running on an RTX 4080 Laptop" live />
      <div className="grid grid-cols-3 gap-2">
        <Figure name="Time" value="1:24:10" />
        <Figure name="Spent" money={986} />
        <Figure name="Cap" money={5000} />
      </div>
      <div className="mk-bars grow">
        {CURVE.map((height, index) => (
          <span
            key={index}
            className={index === CURVE.length - 1 ? "bg-live" : "bg-hairline-tertiary"}
            style={{ height: `${height}%`, ...order(index) }}
          />
        ))}
      </div>
      <div className="flex flex-col border-t border-hairline pt-4 text-caption text-ink-subtle">
        {LOG.map(([left, right]) => (
          <span key={left} className="flex justify-between gap-4" translate="no">
            <code>{left}</code>
            <code className="text-ink-muted">{right}</code>
          </span>
        ))}
      </div>
    </div>
  );
}

/** A finished session: its outputs and the charge. */
export function ResultsPanel() {
  return (
    <div
      role="img"
      aria-label="An example of a finished session: four output files to download and what it was charged"
      className={panel}
    >
      <Head title="Done and settled" />
      <div className="grid grid-cols-3 gap-2">
        <Figure name="Ran" value="1 h 26 min" />
        <Figure name="Charged" money={1012} />
      </div>
      <div className="flex flex-col">
        {(
          [
            ["model.safetensors", "48.2 MB"],
            ["config.json", "2 KB"],
            ["result.json", "1 KB"],
            ["train.log", "36 KB"],
          ] as const
        ).map(([name, size]) => (
          <span key={name} className={`${row} border-t border-hairline py-2`}>
            <code translate="no">{name}</code>
            <span className="tabular text-ink-subtle">{size}</span>
          </span>
        ))}
      </div>
      <Pressed>Download all</Pressed>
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
    >
      <Head title="Can this laptop host?" />
      <div className="flex flex-col">
        {(
          [
            ["Windows 11", "Ready"],
            ["RTX 4060 Laptop, 8 GB", "Ready"],
            ["Virtualization", "On"],
            ["The sandbox", "Ready"],
          ] as const
        ).map(([name, state]) => (
          <span key={name} className={`${row} border-t border-hairline py-2`}>
            <span>{name}</span>
            <span className="flex items-center gap-2 text-ink-subtle">
              <span className="mk-dot" />
              {state}
            </span>
          </span>
        ))}
      </div>
      <Pressed>Link this laptop</Pressed>
    </div>
  );
}

/** The price a host sets, and what they keep of it. */
/** The host's example: an 8 GB laptop at the middle of its size's typical range, in paise an hour, rented 12 hours in a week. */
const EXAMPLE_PRICE = 660;
const WEEK_HOURS = [2, 0.5, 1, 3, 1.5, 1, 3] as const;
const EXAMPLE_WEEK =
  (WEEK_HOURS.reduce((sum, hours) => sum + hours, 0) * EXAMPLE_PRICE * (100 - COMMISSION_PERCENT)) / 100;

export function PricePanel() {
  const price = EXAMPLE_PRICE;
  const kept = (price * (100 - COMMISSION_PERCENT)) / 100;
  return (
    <div
      role="img"
      aria-label={`An example of setting a price by the hour, of which the host keeps ${100 - COMMISSION_PERCENT}%, and pausing while they play`}
      className={panel}
    >
      <Head title="Your price" />
      <span>
        <span className="tabular block text-title" data-money={price}>
          {formatMoney(price)}
        </span>
        <span className="text-small text-ink-subtle">an hour</span>
      </span>
      <div className="flex flex-col">
        <span className={`${row} border-t border-hairline py-2`}>
          <span>You keep, {100 - COMMISSION_PERCENT}%</span>
          <span className="tabular" data-money={kept}>
            {formatMoney(kept)}
          </span>
        </span>
        <span className={`${row} border-t border-hairline py-2`}>
          <span>Pause while I play</span>
          <span className="flex h-5 w-9 items-center justify-end rounded-full bg-volt p-1">
            <span className="size-3 rounded-full bg-on-volt" />
          </span>
        </span>
      </div>
      <Pressed>Save the price</Pressed>
    </div>
  );
}

/** The host's earnings card: a week of days, as tall as each day's share of the busiest. */
export function EarningsPanel() {
  return (
    <div
      role="img"
      aria-label="An example of the host's earnings card: what this week earned so far, a bar for each day, and the next payout"
      className={panel}
    >
      <Head title="Earned this week" />
      <span className="tabular text-title" data-money={EXAMPLE_WEEK}>
        {formatMoney(EXAMPLE_WEEK)}
      </span>
      <div className="mk-bars grow">
        {WEEK_HOURS.map((hours, index) => (
          <span
            key={index}
            className={index === WEEK_HOURS.length - 1 ? "bg-live" : "bg-hairline-tertiary"}
            style={{ height: `${(hours / 3) * 100}%`, ...order(index) }}
          />
        ))}
      </div>
      <span className={`${row} border-t border-hairline pt-4`}>
        <span className="text-ink-subtle">Next payout</span>
        <span>Monday</span>
      </span>
    </div>
  );
}
