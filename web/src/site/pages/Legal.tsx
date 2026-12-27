import type { LegalPage } from "../context";
import { SECURITY } from "../paths";
import { muted } from "../ui";
import { Grievance } from "./Contact";
import { Reading, sectionsOf, type Section } from "./Reading";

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

const ORDER: LegalPage["page"][] = ["terms", "host-terms", "refunds", "privacy"];

/** The one list the legal pages share, with how to report a security problem at its end. */
export function legalList(pages: LegalPage[], set = "in") {
  const mine = pages.filter((page) => page.set === set);
  const links = ORDER.flatMap((name) => mine.filter((page) => page.page === name)).map((page) => ({
    href: page.path,
    label: LEGAL_TITLES[page.page],
  }));
  return [{ title: "Legal", links: [...links, { href: SECURITY, label: "Security" }] }];
}

/** What Privacy says beside the lawyer's text, with the grievance officer. */
const PRIVACY_SECTIONS: Section[] = [
  { id: "do-not-sell", text: "Do not sell or share" },
  { id: "cookies", text: "Cookies" },
  { id: "grievance", text: "Grievance officer" },
];

/**
 * One legal page (ADR 0066): the lawyer's text, or that it's being drafted. Privacy also says, whichever law the reader has, the
 * two things that are already true of what's built, and names the grievance officer.
 */
export function Legal({
  page,
  pages,
  apiUrl,
}: {
  page: LegalPage;
  pages: LegalPage[];
  apiUrl: string | null;
}) {
  const privacy = page.page === "privacy";
  return (
    <Reading
      label="Legal"
      groups={legalList(pages, page.set)}
      path={page.path}
      title={LEGAL_TITLES[page.page]}
      note={page.version}
      sections={[...sectionsOf(page.html ?? ""), ...(privacy ? PRIVACY_SECTIONS : [])]}
    >
      {page.html === null ? (
        <div>
          <p className={muted}>Being drafted.</p>
          <p className={muted}>{NOTE[page.page]}</p>
        </div>
      ) : (
        <div dangerouslySetInnerHTML={{ __html: page.html }} />
      )}
      {privacy && (
        <div>
          <h2 id="do-not-sell">We don&apos;t sell or share your personal information</h2>
          <p>
            We don&apos;t sell it, and we don&apos;t share it for advertising, so there&apos;s nothing to opt
            out of. That includes what California&apos;s law calls selling or sharing.
          </p>
          <h2 id="cookies">Cookies</h2>
          <p>
            We keep only what the site needs to work: that you&apos;re signed in, and choices you made, such
            as light or dark and your currency. There&apos;s no advertising and no tracking, so there&apos;s
            no banner to answer. Pages do tell us how fast they loaded and what broke, with nothing that says
            who you are.
          </p>
          <Grievance apiUrl={apiUrl} />
        </div>
      )}
    </Reading>
  );
}
