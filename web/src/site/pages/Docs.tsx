import type { DocPage } from "../context";
import { API_OPERATIONS, API_SCHEMAS, CLI, CONTACT, DOCS, FAQ, SDK } from "../paths";
import { Reading, sectionsOf } from "./Reading";
import { link } from "../ui";

/** The docs' own list: what to read first, the references, and hosting. A page in none of them is listed with the first. */
const REFERENCE = [CLI, SDK, API_OPERATIONS, API_SCHEMAS];
const HOSTING = `${DOCS}hosting/`;

/** Every docs page in the order the list has them, for the list and for next and previous. */
function groupsOf(pages: DocPage[]) {
  const first = pages.filter((page) => !REFERENCE.includes(page.path) && page.path !== HOSTING);
  // The questions come after the guides.
  const guides = [...first.filter((page) => page.path !== FAQ), ...first.filter((page) => page.path === FAQ)];
  return [
    { title: "Guides", pages: guides },
    { title: "Reference", pages: pages.filter((page) => REFERENCE.includes(page.path)) },
    { title: "Hosting", pages: pages.filter((page) => page.path === HOSTING) },
  ].filter((group) => group.pages.length > 0);
}

/**
 * A docs page (ADR 0029): written in Markdown (docs/site/) or generated from the catalog, the command line and the API
 * contract (scripts/site/), and rendered to HTML when the site is built, in the reading page with the docs' own list,
 * what's on the page, and the pages before and after it.
 */
export function Docs({ page, pages }: { page: DocPage; pages: DocPage[] }) {
  const groups = groupsOf(pages);
  const all = groups.flatMap((group) => group.pages);
  const at = all.findIndex((candidate) => candidate.path === page.path);
  const [before, after] = [all[at - 1], all[at + 1]];
  return (
    <Reading
      label="Docs"
      own
      path={page.path}
      title={page.title}
      groups={groups.map((group) => ({
        title: group.title,
        links: group.pages.map((one) => ({ href: one.path, label: one.title })),
      }))}
      sections={sectionsOf(page.html)}
      after={
        <>
          <nav aria-label="Next and previous" className="read-next">
            {before && (
              <a href={before.path} rel="prev">
                <span className="text-caption text-ink-subtle">Previous</span>
                {before.title}
              </a>
            )}
            {after && (
              <a href={after.path} rel="next" className="ms-auto text-end">
                <span className="text-caption text-ink-subtle">Next</span>
                {after.title}
              </a>
            )}
          </nav>
          <p className="mt-6 text-small text-ink-subtle">
            Something wrong or missing?{" "}
            <a href={CONTACT} className={link}>
              Contact
            </a>
          </p>
        </>
      }
    >
      <div dangerouslySetInnerHTML={{ __html: page.html }} />
    </Reading>
  );
}
