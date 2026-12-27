import { Fragment } from "react";
import { GPU_CLASSES } from "../gpus";
import { PRICING, type EntryLinks } from "../paths";
import { band, heading, largeButton, lede, link, pageHead, primaryButton } from "../ui";

const COLUMNS = [
  ["Running a model", "inference"],
  ["Fine-tuning with QLoRA", "qlora"],
  ["Also fits", "also"],
] as const;

/** "4-bit" kept on one line. */
const unbroken = (text: string) =>
  text.split(/(4-bit)/).map((piece, index) =>
    piece === "4-bit" ? (
      <span key={index} className="whitespace-nowrap">
        {piece}
      </span>
    ) : (
      piece
    ),
  );

/**
 * What each GPU memory class can run (ADR 0029), as one table to compare the sizes in. Static: nothing here is measured
 * on our hosts, so the page says it is typical before the table does, and no price is quoted (those are on the pricing page, from the live
 * range).
 */
export function Gpus({ links }: { links: EntryLinks }) {
  return (
    <>
      <div className={pageHead}>
        <h1 className={heading}>What each GPU can run</h1>
        <p className={lede}>
          A GPU&apos;s memory decides most of what fits. You ask for a size, and we give you the best free GPU
          that has at least that much. Everything below is typical: what a card of that size usually manages,
          not a guarantee for your model or your settings.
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
                      <span className="whitespace-nowrap">{card}</span>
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
    </>
  );
}
