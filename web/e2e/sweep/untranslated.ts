import type { Page } from "@playwright/test";

/**
 * What's still plain English on a page drawn in a pseudo-language (scripts/pseudo-words.ts): words of ours that skipped the
 * language layer. What the API gave is nobody's to translate (a laptop's name, a message, an amount), so everything in its
 * answers is left out, as are code, logs, the product's name and what `translate="no"` marks.
 */
const NAMES =
  /\b(IdleO|idleo|NVIDIA|GeForce|RTX|GTX|Laptop|GPU|Ti|Super|Windows|Linux|Google|GitHub|Razorpay(X)?|Stripe|UPI|PAN|GSTIN?|TDS|CSV|PDF|API|SDK|CLI|JSON|USD|INR|EUR|JPY|BHD|GBP|IST|UTC|GMT|GMV|WSL|PCIe|[KMGT]i?B|Mbit|ms?|min|h|am|pm|AM|PM|GeoNames|CC BY)\b/gi;

/** A date in the made-up English is an English one: the right-to-left language's are Arabic, where one written by hand shows. */
const DATES =
  /\b(Jan|Feb|Mar|Apr|May|June?|July?|Aug|Sept?|Oct|Nov|Dec|January|February|March|April|August|September|October|November|December|Mon|Tue|Wed|Thu|Fri|Sat|Sun|Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|India|Germany|Japan|Bahrain|United States)\b/gi;

/** Keeps every piece of text the API has answered with, for telling it from ours. */
export class Given {
  private readonly text = new Set<string>();

  add(value: unknown): void {
    if (typeof value === "string") {
      this.text.add(value.replace(/\s+/g, " ").trim().toLowerCase());
    } else if (value !== null && typeof value === "object") {
      Object.values(value).forEach((inner) => this.add(inner));
    }
  }

  /** What's left of a text once everything the API gave is taken out of it. */
  without(text: string): string {
    let left = text.toLowerCase();
    if ([...this.text].some((given) => given.includes(left))) {
      return "";
    }
    for (const given of [...this.text].sort((a, b) => b.length - a.length)) {
      if (given.length > 2 && left.includes(given)) {
        left = left.replaceAll(given, " ");
      }
    }
    return left;
  }
}

/** Each text found in English, and the element it's in (its tag, and its parent's), to find what skipped the language layer. */
export async function untranslated(
  page: Page,
  given: Given,
  english: boolean,
): Promise<{ text: string; where: string }[]> {
  // Signed out, nobody's language is known.
  if (new URL(page.url()).pathname.startsWith("/sign-in/")) {
    return [];
  }
  const shown = await page
    .evaluate(() => {
      const found: [string, string][] = [];
      const where = (element: Element, attribute = "") =>
        `${element.parentElement?.tagName.toLowerCase() ?? ""} > ${element.tagName.toLowerCase()}${attribute ? `[${attribute}]` : ""}`;
      const ours = (element: Element | null) =>
        element !== null &&
        !element.closest("code,pre,kbd,samp,script,style,noscript,textarea,svg,[translate=no]") &&
        !element.closest(".docs,[data-docs]");
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
      while (walker.nextNode()) {
        const element = walker.currentNode.parentElement;
        if (ours(element) && element!.getClientRects().length > 0) {
          found.push([walker.currentNode.textContent ?? "", where(element!)]);
        }
      }
      for (const element of document.querySelectorAll("[aria-label],[title],[placeholder],[alt]")) {
        if (ours(element)) {
          for (const name of ["aria-label", "title", "placeholder", "alt"]) {
            found.push([element.getAttribute(name) ?? "", where(element, name)]);
          }
        }
      }
      // A docs page's title is the docs' own (docs/site/, in English).
      if (!document.title.includes(" · Docs · ")) {
        found.push([document.title, "title"]);
      }
      return found;
    })
    .catch(() => [] as [string, string][]);
  const seen = new Set<string>();
  return (
    shown
      // An id is cut to its end, "…0000cccc".
      .map(([text, at]) => ({
        text: text
          .replace(/…[0-9a-f]+/g, "")
          .replace(/\s+/g, " ")
          .trim(),
        where: at,
      }))
      // A pseudo-sentence, whole or a piece of one around an element, has marks on its letters.
      .filter(
        ({ text }) => /[A-Za-z]{3}/.test(text) && text.normalize("NFD") === text && !/[[\]~]/.test(text),
      )
      .filter(({ text }) =>
        /[a-z]{3}/i.test(
          given
            .without(text)
            .replace(NAMES, " ")
            .replace(english ? DATES : /$^/, " "),
        ),
      )
      .filter(({ text }) => !seen.has(text) && Boolean(seen.add(text)))
  );
}
