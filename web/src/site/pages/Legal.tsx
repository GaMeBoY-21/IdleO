import type { LegalPage } from "../context";
import { band, column, heading, muted, sectionTitle } from "../ui";
import { Grievance } from "./Contact";
import { Placeholder } from "./Placeholder";

export const LEGAL_TITLES: Record<LegalPage["page"], string> = {
  terms: "Terms",
  privacy: "Privacy",
  "host-terms": "Host terms",
  refunds: "Refunds",
};

/** What each page says, for search results and links, once it has a text. */
export const LEGAL_DESCRIPTIONS: Record<LegalPage["page"], (name: string) => string> = {
  terms: (name) => `The terms for using ${name}: who may use it, what isn't allowed, and what we promise.`,
  privacy: (name) => `What ${name} keeps about you, why, for how long, and how to see it or delete it.`,
  "host-terms": (name) =>
    `What hosts agree to when ${name} runs renters' jobs on their machines, and how earnings work.`,
  refunds: (name) => `When ${name} gives credit back for a session, and how refunds work.`,
};

const NOTE: Record<LegalPage["page"], string> = {
  terms: "The terms will be here before the first outside tester signs in.",
  privacy: "The privacy notice will be here before the first outside tester signs in.",
  "host-terms": "What a host agrees to will be here before hosting opens.",
  refunds: "When credit and sessions are refunded will be here before payments open.",
};

/**
 * One legal page (ADR 0066): the lawyer's text, or that it's being drafted. Privacy also says, whichever law the reader has, the
 * two things that are already true of what's built, and names the grievance officer.
 */
export function Legal({ page, apiUrl }: { page: LegalPage; apiUrl: string | null }) {
  const title = LEGAL_TITLES[page.page];
  return (
    <>
      {page.html === null ? (
        <Placeholder title={title} note={NOTE[page.page]} />
      ) : (
        <article className={`docs ${column} ${band}`}>
          <h1 className={`${heading} mb-6`}>{title}</h1>
          <div className="max-w-prose" dangerouslySetInnerHTML={{ __html: page.html }} />
        </article>
      )}
      {page.page === "privacy" && (
        <section className={`${column} flex flex-col gap-6 pb-12`}>
          <div id="do-not-sell" className="max-w-prose">
            <h2 className={sectionTitle}>We don&apos;t sell or share your personal information</h2>
            <p className={`${muted} mt-2`}>
              We don&apos;t sell it, and we don&apos;t share it for advertising, so there&apos;s nothing to
              opt out of. That includes what California&apos;s law calls selling or sharing.
            </p>
          </div>
          <div id="cookies" className="max-w-prose">
            <h2 className={sectionTitle}>Cookies</h2>
            <p className={`${muted} mt-2`}>
              We keep only what the site needs to work: that you&apos;re signed in, and choices you made, such
              as light or dark and your currency. There&apos;s no advertising and no tracking, so there&apos;s
              no banner to answer. Pages do tell us how fast they loaded and what broke, with nothing that
              says who you are.
            </p>
          </div>
          <Grievance apiUrl={apiUrl} className="max-w-prose" />
        </section>
      )}
    </>
  );
}
