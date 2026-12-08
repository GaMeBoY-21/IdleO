// The legal pages (ADR 0066, docs/site/legal/README.md): four for each set of texts, from the lawyer's Markdown when there is one.
import { existsSync, readdirSync, readFileSync } from "node:fs";
import type { LegalPage } from "../../src/site/context.ts";
import { toHtml, withProductName } from "./docs.ts";

const PAGES = ["terms", "privacy", "host-terms", "refunds"] as const;
/** India's, whose pages are at the website's own short addresses. */
const FIRST = "in";

export function legalPages(directory: string): LegalPage[] {
  const sets = readdirSync(directory, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name);
  return sets.flatMap((set) =>
    PAGES.map((page) => {
      const file = `${directory}/${set}/${page}.md`;
      return {
        path: set === FIRST ? `/${page}/` : `/legal/${set}/${page}/`,
        page,
        html: existsSync(file) ? toHtml(withProductName(readFileSync(file, "utf8"))) : null,
      };
    }),
  );
}
