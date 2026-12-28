import { say } from "virtual:words";
import { Fragment } from "react";
import { brand } from "@/brand/brand";
import { GPU_CLASSES } from "../gpus";
import { PRICING, type EntryLinks } from "../paths";
import { band, bandTitle, heading, largeButton, lede, link, pageHead, primaryButton } from "../ui";

const COLUMNS = [
  ["Running a model", "inference"],
  ["Fine-tuning with QLoRA", "qlora"],
  ["Also fits", "also"],
] as const;

/** "4-bit" kept on one line, in the reader's language: said here, before it's in pieces. */
const unbroken = (text: string) =>
  say(text)
    .split(/(4-bit)/)
    .map((piece, index) =>
      piece === "4-bit" ? (
        <span key={index} className="whitespace-nowrap">
          {piece}
        </span>
      ) : (
        piece
      ),
    );

/**
 * What each GPU memory class can run (ADR 0029), as one table to compare the sizes in: nothing in it is measured on our
 * hosts, so the page says it is typical before the table does. Under it, the models enough laptops here were measured
 * with, fastest first, once there are any (src/site/islands/gpus.ts). No price is quoted (those are on the pricing page,
 * from the live range), and nothing says how many hosts are online.
 */
export function Gpus({ apiUrl, links }: { apiUrl: string | null; links: EntryLinks }) {
  return (
    <>
      <div className={pageHead}>
        <h1 className={heading}>What each GPU can run</h1>
        <p className={lede}>
          A GPU&apos;s memory decides most of what fits. Signed in, you see each GPU that&apos;s online and
          rent the one you pick. This table is typical: what a card of that size usually manages, not a
          guarantee for your model or your settings.
        </p>
      </div>
      <section className={band}>
        <table className="site-table gpu-table">
          <thead>
            <tr>
              <th scope="col">GPU memory</th>
              <th scope="col">Typical cards</th>
              {COLUMNS.map(([name]) => (
                <th key={name} scope="col">
                  {name}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {GPU_CLASSES.map((gpu) => (
              <tr key={gpu.gb}>
                <th scope="row" className="tabular text-card text-ink">
                  {gpu.gb} GB
                </th>
                <td>
                  {gpu.cards.map((card, index) => (
                    <Fragment key={card}>
                      {index > 0 && ", "}
                      <span className="xl:whitespace-nowrap">{card}</span>
                    </Fragment>
                  ))}
                </td>
                {COLUMNS.map(([name, key]) => (
                  <td key={key} data-label={name}>
                    {key === "qlora" ? `${gpu.qlora}. ${gpu.batch}.` : unbroken(gpu[key])}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
        <div className="mt-6 flex flex-wrap items-start justify-between gap-6">
          <p className="max-w-prose text-small text-ink-subtle">
            A laptop GPU runs at lower power than the desktop card with the same name, so it&apos;s slower for
            the same memory. Some cards have more or less memory than their name suggests; we count the memory
            the card reports. What each costs is on{" "}
            <a href={PRICING} className={link}>
              Pricing
            </a>
            .
          </p>
          <a href={links.getStarted} className={`${primaryButton} ${largeButton}`}>
            Get started
          </a>
        </div>
      </section>
      <section className={band} data-measured="" data-api={apiUrl ?? ""} hidden aria-labelledby="measured">
        <h2 id="measured" className={bandTitle}>
          Measured on {brand.name}
        </h2>
        <p className="mt-2 max-w-prose text-small text-ink-subtle">
          Our app runs the same test on every laptop&apos;s own GPU. This is the middle result for each model.
          Higher is faster: twice the number is twice the work in the same time.
        </p>
        <table className="site-table mt-6">
          <thead>
            <tr>
              <th scope="col">GPU</th>
              <th scope="col" className="text-end">
                GPU memory
              </th>
              <th scope="col" className="text-end">
                Speed
              </th>
            </tr>
          </thead>
          <tbody />
        </table>
      </section>
    </>
  );
}
