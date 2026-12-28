import type { Page } from "@playwright/test";

/**
 * Text drawn over other text: two pieces of it in the page's own flow that share more than a few pixels each way. What the
 * browser leaves undrawn until it's near the window (`content-visibility`) is drawn for the look: until then its text has no place.
 */
export async function overlaps(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const drawn = new CSSStyleSheet();
    drawn.replaceSync("* { content-visibility: visible !important; }");
    document.adoptedStyleSheets.push(drawn);
    type Piece = { element: Element; text: string; box: DOMRect };
    /** Fixed and sticky bars, dialogs and tooltips cover the page on purpose, as does anything on its way in or out. */
    const apart = (element: Element): boolean => {
      for (let at: Element | null = element; at && at !== document.body; at = at.parentElement) {
        const style = getComputedStyle(at);
        if (
          /fixed|sticky|absolute/.test(style.position) ||
          Number(style.opacity) < 0.1 ||
          style.visibility === "hidden" ||
          (style.overflow !== "visible" && at.getBoundingClientRect().height < 2)
        ) {
          return true;
        }
      }
      return false;
    };
    /** What of it shows: its own box, cut to everything around it that clips. */
    const shown = (element: Element, box: DOMRect): DOMRect => {
      let { left, right, top, bottom } = box;
      for (let at: Element | null = element; at && at !== document.body; at = at.parentElement) {
        if (getComputedStyle(at).overflow !== "visible") {
          const clip = at.getBoundingClientRect();
          left = Math.max(left, clip.left);
          right = Math.min(right, clip.right);
          top = Math.max(top, clip.top);
          bottom = Math.min(bottom, clip.bottom);
        }
      }
      return new DOMRect(left, top, Math.max(0, right - left), Math.max(0, bottom - top));
    };
    const pieces: Piece[] = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    while (walker.nextNode()) {
      const node = walker.currentNode;
      const text = (node.textContent ?? "").trim();
      const element = node.parentElement;
      const folded = element?.closest("details:not([open])");
      if (folded && !element?.closest("summary")) {
        continue;
      }
      if (text === "" || !element || element.closest("svg,script,style,noscript,option") || apart(element)) {
        continue;
      }
      const range = document.createRange();
      range.selectNodeContents(node);
      // A line's box is its font's, which for a large tight headline is taller than the line it takes.
      const tall = Number.parseFloat(getComputedStyle(element).lineHeight) || Infinity;
      for (const rect of range.getClientRects()) {
        const spare = Math.max(0, (rect.height - tall) / 2);
        const line = new DOMRect(rect.x, rect.y + spare, rect.width, rect.height - spare * 2);
        const box = shown(element, line);
        if (box.width > 4 && box.height > 4) {
          pieces.push({ element, text, box });
        }
      }
    }
    pieces.sort((a, b) => a.box.top - b.box.top);
    const found = new Set<string>();
    pieces.forEach((one, index) => {
      for (let next = index + 1; next < pieces.length && pieces[next]!.box.top < one.box.bottom - 4; next++) {
        const other = pieces[next]!;
        const across = Math.min(one.box.right, other.box.right) - Math.max(one.box.left, other.box.left);
        const down = Math.min(one.box.bottom, other.box.bottom) - other.box.top;
        // A line's box is taller than its letters: a third of it is letters on letters.
        if (
          across > 3 &&
          down > Math.min(one.box.height, other.box.height) / 3 &&
          one.element !== other.element
        ) {
          found.add(`"${one.text.slice(0, 40)}" and "${other.text.slice(0, 40)}"`);
        }
      }
    });
    document.adoptedStyleSheets = document.adoptedStyleSheets.filter((sheet) => sheet !== drawn);
    return [...found].slice(0, 10);
  });
}
