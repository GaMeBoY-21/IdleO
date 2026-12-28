import type { EntryLinks } from "./paths";
import type { HourlyRange, PageExample } from "./pricing";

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
  /** Whether it can be booked now: the production catalog has a template for it. If not, what it takes is read from the
   * development catalog's mirror. The pages say which by themselves, so they never promise one that isn't there. */
  open: boolean;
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
  /** Whose texts these are: a folder of docs/site/legal/ ("in"). */
  set: string;
  page: "terms" | "privacy" | "host-terms" | "refunds";
  /** "Version pilot-2026-12.", the text's own first words. */
  version: string | null;
  html: string | null;
}

/** One published release of the Windows app (ADR 0094, docs/site/releases/). */
export interface Release {
  version: string;
  /** The day it was first published, "2027-01-04". */
  released: string;
  /** The page's text: what changed, the files' hashes and how to check them. */
  html: string;
  /** Every file of it and its SHA-256, the programs inside the zip included. */
  files: { name: string; sha256: string }[];
  /** The signed manifest's exact bytes, in base64, and its signature. */
  manifest: string;
  signature: string;
}

/** Everything a build knows that the pages need (scripts/build-site.ts makes it). */
export interface SiteContext {
  /** The product's API origin, for the pages that ask it for live prices; null if the build has none. */
  apiUrl: string | null;
  /** Where the buttons that enter the app and the host site lead (`IDLEO_APP_URL`, `IDLEO_HOST_URL`, src/site/paths.ts). */
  links: EntryLinks;
  services: ServiceInfo[];
  examples: PageExample[];
  /** Each GPU memory class's typical price, paise an hour, from the price table at build time: what the pages show until
   * live prices arrive (scripts/site/prices.ts). */
  typical: Record<number, HourlyRange>;
  docs: DocPage[];
  legal: LegalPage[];
  releases: Release[];
  /** The release key, as a PEM file. */
  releaseKey: string;
}

/** What a page needs the document around it to say and load. */
export interface PageDef {
  path: string;
  title: string;
  description: string;
  body: React.ReactNode;
  /** The scripts the page loads: none, unless it has something live. `motion` loads the home page's planet. */
  islands: (
    "pricing" | "gpus" | "landing" | "earn" | "contact" | "grievance" | "schemaLinks" | "reading" | "motion"
  )[];
  /** Whether its headlines are in the display face (web/DESIGN.md "The website"), which it then preloads. */
  marketing?: boolean;
}
