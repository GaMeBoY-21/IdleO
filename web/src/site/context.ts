import type { EntryLinks } from "./paths";
import type { HourlyRange, WorkedExample } from "./pricing";

/** What an input a service takes looks like to a reader (from templates/catalog.yaml). */
export interface ServiceInput {
  name: string;
  label: string;
  help: string;
  kind: "folder" | "file";
  accepts: string[];
  required: boolean;
  maxSizeGb: number | null;
}

export interface ServiceQuestion {
  label: string;
  help: string | null;
  /** The choices, when it's a choice: the preset's options, or the GPU memory sizes. */
  choices: string[];
}

export interface ServiceInfo {
  id: string;
  name: string;
  tagline: string;
  /** What the renter brings, and what they get back, from the template. */
  description: string | null;
  youGet: string | null;
  inputs: ServiceInput[];
  questions: ServiceQuestion[];
  /** Where the inputs came from: the production catalog's own template, or the development catalog's mirror. */
  source: "catalog" | "development";
}

/** One page of the docs, its body already rendered to HTML at build time. */
export interface DocPage {
  /** "/docs/", "/docs/cli/"… */
  path: string;
  title: string;
  description: string;
  html: string;
}

/** One of the four legal pages of one set of texts (ADR 0066, docs/site/legal/): the lawyer's text, or none yet. */
export interface LegalPage {
  path: string;
  page: "terms" | "privacy" | "host-terms" | "refunds";
  html: string | null;
}

/** Everything a build knows that the pages need (scripts/build-site.ts makes it). */
export interface SiteContext {
  /** The product's API origin, for the pages that ask it for live prices; null if the build has none. */
  apiUrl: string | null;
  /** Where the buttons that enter the app and the host site lead (`IDLEO_APP_URL`, `IDLEO_HOST_URL`, src/site/paths.ts). */
  links: EntryLinks;
  services: ServiceInfo[];
  examples: WorkedExample[];
  /** Each GPU memory class's typical price, paise an hour, from the price table at build time: what the pages show until
   * live prices arrive (scripts/site/prices.ts). */
  typical: Record<number, HourlyRange>;
  docs: DocPage[];
  legal: LegalPage[];
}

/** What a page needs the document around it to say and load. */
export interface PageDef {
  path: string;
  title: string;
  description: string;
  body: React.ReactNode;
  /** The scripts the page loads: none, unless it has something live. `motion` loads the marketing pages' motion build. */
  islands: ("pricing" | "landing" | "earn" | "contact" | "grievance" | "schemaLinks" | "motion")[];
  /** A marketing page (web/DESIGN.md "Marketing expression"): the header over its night hero, and the large wordmark. */
  marketing?: boolean;
}
