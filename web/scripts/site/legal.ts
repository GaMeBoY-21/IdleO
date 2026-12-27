// The legal pages (ADR 0066, docs/site/legal/README.md): four for each set of texts, from the lawyer's Markdown when there is one.
import { existsSync, readdirSync, readFileSync } from "node:fs";
import type { LegalPage } from "../../src/site/context.ts";
import { server } from "../domain.ts";
import { toHtml, withProductName } from "./docs.ts";

const PAGES = ["terms", "privacy", "host-terms", "refunds"] as const;
/** India's, whose pages are at the website's own short addresses. */
const FIRST = "in";

/** Whose server it is and its city, which a text writes as `{{server-company}}` and `{{server-city}}` (ADR 0080). */
const withServer = (markdown: string): string =>
  markdown.replaceAll("{{server-company}}", server().company).replaceAll("{{server-city}}", server().city);

export function legalPages(directory: string): LegalPage[] {
  const sets = readdirSync(directory, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name);
  return sets.flatMap((set) =>
    PAGES.map((page) => {
      const file = `${directory}/${set}/${page}.md`;
      const html = existsSync(file) ? toHtml(withServer(withProductName(readFileSync(file, "utf8")))) : null;
      // A text opens with its version, which the page sets in small type under its title.
      const [, version, rest] = /^<p>(Version [\w-]+\.) ([\s\S]*)$/.exec(html ?? "") ?? [];
      return {
        path: set === FIRST ? `/${page}/` : `/legal/${set}/${page}/`,
        set,
        page,
        version: version ?? null,
        html: rest ? `<p>${rest}` : html,
      };
    }),
  );
}
