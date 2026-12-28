import { COMMISSION_PERCENT } from "@/lib/hosting";
import type { SiteContext } from "../context";
import { EXAMPLE_CLASS_GB } from "../examples";
import { RENTING_TODAY } from "../marketing/content";
import { OpenCountries } from "../marketing/countries";
import { exampleCost, typicalRows } from "../pricing";
import { bandTitle, heading, largeButton, lede, link, pageHead, pricingBand, primaryButton } from "../ui";
import { GPUS } from "../paths";
import { PriceTable } from "./PriceTable";

const BILLING = [
  [
    "By the minute",
    "A GPU is charged per minute. A minute that has started counts as a whole one. A minute is charged only when both the host's laptop and our servers saw it run. That's how we agree on the time; it isn't proof of what the GPU worked out.",
  ],
  [
    "A hold of 30 minutes",
    "When you rent a GPU we set aside up to 30 minutes of its price from your credit. It's a hold, not a charge: it's released as your session settles.",
  ],
  [
    "Settled as it runs",
    "Your session is settled every 15 minutes and again when it ends. The hold is topped up as it goes, and when your credit can't cover more, the session is stopped.",
  ],
  [
    "Your spending cap",
    "Every session has a cap, the most it may cost you, shown before you rent. It stops there, and a session never takes your credit below zero.",
  ],
  [
    "Lost time is refunded",
    "If a host drops out, minutes after your job's last saved checkpoint are waived, and any already charged are given back. A job that saved none gets all its minutes on that laptop back.",
  ],
  [
    `Our ${COMMISSION_PERCENT}% share`,
    `Of what you pay for a session, the host who ran it keeps ${100 - COMMISSION_PERCENT}% and we keep ${COMMISSION_PERCENT}%. It's inside the price you see, not added on top.`,
  ],
] as const;

/**
 * The pricing page (ADR 0029). Its figures are the price table's typical ones as built (scripts/site/prices.ts), each
 * said to be typical, and src/site/islands/pricing.ts puts the live ones in their place from
 * GET /v1/public/availability once it has them; nothing waits to be filled and nothing moves.
 */
export function Pricing({ context }: { context: SiteContext }) {
  return (
    <>
      <div className={pageHead}>
        <h1 className={heading}>Pricing</h1>
        <p className={lede}>
          Prices are an hour&apos;s, charged by the minute. You pay for the minutes your session runs, at the
          price of the GPU you picked.
        </p>
        <p className="text-small text-ink-subtle">{RENTING_TODAY}</p>
      </div>
      <section className={pricingBand} aria-labelledby="prices">
        <PriceTable
          apiUrl={context.apiUrl}
          typical={context.typical}
          head={
            <h2 id="prices" className={bandTitle}>
              What a GPU costs
            </h2>
          }
        />
      </section>
      <section className={`${pricingBand} price-examples`} aria-labelledby="examples">
        <div className="flex flex-col gap-2">
          <h2 id="examples" className={bandTitle}>
            Two examples
          </h2>
          <p className="text-small text-ink-subtle">
            The minutes times the {EXAMPLE_CLASS_GB} GB prices above. A job&apos;s real cost depends on how
            long it runs and the GPU it gets.
          </p>
        </div>
        <table className="site-table">
          <thead>
            <tr>
              <th scope="col">Run</th>
              <th scope="col">Time</th>
              <th scope="col" className="text-end">
                Cost
              </th>
            </tr>
          </thead>
          <tbody>
            {context.examples.map((example) => (
              <tr
                key={example.label}
                data-example=""
                data-minutes={example.minutes}
                data-gb={example.gpuMemoryGb}
                data-label={example.label}
              >
                <th scope="row" className="font-medium text-ink">
                  {example.label}
                </th>
                <td>{example.minutes} minutes</td>
                <td data-role="cost" className="tabular text-end text-ink">
                  {exampleCost(example, typicalRows(context.typical))}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
      <section className={pricingBand} aria-labelledby="billing">
        <h2 id="billing" className={bandTitle}>
          How billing works
        </h2>
        <dl className="billing">
          {BILLING.map(([title, text]) => (
            <div key={title}>
              <dt className="text-card text-ink">{title}</dt>
              <dd className="mt-1 text-body text-ink-subtle">{text}</dd>
            </div>
          ))}
        </dl>
        <div className="mt-10 flex flex-wrap items-center gap-6">
          <a href={context.links.getStarted} className={`${primaryButton} ${largeButton}`}>
            Get started
          </a>
          <a href={GPUS} className={`${link} text-small`}>
            What each GPU can run
          </a>
        </div>
      </section>
      <OpenCountries side="renting" apiUrl={context.apiUrl} />
    </>
  );
}
