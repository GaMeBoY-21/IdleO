import type { ReactNode } from "react";
import { column } from "../ui";

export interface ReadingLink {
  href: string;
  label: string;
  /** A maker's own name, the same in every language. */
  name?: boolean;
}

export interface Section {
  id: string;
  text: string;
  /** A heading of the text's own, which is in English (docs/site/). */
  own?: boolean;
}

/** The second-level headings of a page that arrived as HTML (the docs, the legal texts), for "On this page". */
export function sectionsOf(html: string): Section[] {
  return [...html.matchAll(/<h2 id="([^"]+)">([\s\S]*?)<\/h2>/g)].map(([, id, text]) => ({
    id: id!,
    own: true,
    text: text!
      .replace(/<[^>]*>/g, "")
      .replace(/&#39;/g, "'")
      .replace(/&quot;/g, '"')
      .replace(/&lt;/g, "<")
      .replace(/&gt;/g, ">")
      .replace(/&amp;/g, "&"),
  }));
}

const item =
  "flex min-h-control items-center text-small text-ink-subtle hover:text-ink aria-[current=page]:text-ink pointer-coarse:min-h-touch";

/**
 * The reading page (web/DESIGN.md "Reading"): the page's siblings on the left, its text in the middle at a length a line
 * can be read at, and what's on it on the right, following the scroll (src/site/islands/reading.ts). Below 1200 px the
 * right one goes, and on a phone the siblings are one row over the text. The terms, the docs, Security and the
 * virtualization pages are all this.
 */
export function Reading({
  label,
  groups,
  own = false,
  path,
  title,
  note,
  sections,
  children,
  after,
}: {
  /** What the siblings are, said to a screen reader. */
  label: string;
  /** The siblings, under a name each when there's more than one group. */
  groups: { title: string; links: ReadingLink[] }[];
  /** The siblings are named as the docs name them, in English (docs/site/). */
  own?: boolean;
  path: string;
  title: string;
  /** One small line under the title: a legal text's version. */
  note?: string | null;
  sections: Section[];
  children: ReactNode;
  after?: ReactNode;
}) {
  return (
    <div className={`${column} read`}>
      <nav aria-label={label} className="read-list" data-docs={own || undefined}>
        {groups.map((group) => (
          <div key={group.title}>
            <p className="read-group">{group.title}</p>
            <ul>
              {group.links.map((link) => (
                <li key={link.href}>
                  <a
                    href={link.href}
                    translate={link.name ? "no" : undefined}
                    aria-current={link.href === path ? "page" : undefined}
                    className={item}
                  >
                    {link.label}
                  </a>
                </li>
              ))}
            </ul>
          </div>
        ))}
      </nav>
      <article className="docs min-w-0">
        <h1 className="text-title text-ink">{title}</h1>
        {note && <p className="read-note text-small text-ink-subtle">{note}</p>}
        {children}
        {after}
      </article>
      {sections.length > 1 && (
        <nav aria-label="On this page" className="read-toc" data-toc="">
          <p className="read-group">On this page</p>
          <ul>
            {sections.map((section) => (
              <li key={section.id} data-docs={section.own || undefined}>
                <a href={`#${section.id}`} className="read-toc-link">
                  {section.text}
                </a>
              </li>
            ))}
          </ul>
        </nav>
      )}
    </div>
  );
}
