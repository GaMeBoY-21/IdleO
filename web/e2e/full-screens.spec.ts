import { expect, test, type Page } from "@playwright/test";
import { writeFileSync } from "node:fs";
import * as data from "./fixtures";
import { hostApi, renterApi } from "./fixtures-sites";
import { HOST_URL } from "./sites";
import { fakeApi, signIn } from "./support";

/**
 * "Full" (ADR 0058): at 1440 x 900, the first screen of every main page of both sites holds real content, with no large
 * empty area. The check is simple on purpose: a grid of points over the first screen beside the sidebar, each counted as
 * content when what's under it is a tile, a named section (a tile without a box), a heading, text or a control, and empty when it's only the page's background
 * between them. A page fails under 60%. Every page's figure goes to the log (and E2E_FULL_REPORT, for the run's summary).
 */
const LEAST = 0.6;
const COLUMNS = 36;
const ROWS = 22;

/**
 * `asserted: false`: measured and reported, not held to the bar (ADR 0058): Book's first step is a short chooser by
 * design, and My files is as long as what a renter keeps, four uploads in these fixtures.
 * `short: true`: a page as long as what's in it (two laptops, three payouts, a few questions), whose rows are 36 to 40 px tall (web/DESIGN.md
 * "Lists"): held to the same bar down to the last thing on it, so nothing on it leaves half the window empty beside it.
 */
const PAGES: {
  site: "app" | "host";
  path: string;
  name: string;
  ready: string;
  asserted?: false;
  short?: true;
}[] = [
  { site: "app", path: "/", name: "renter home", ready: "Start a session" },
  { site: "app", path: "/book/", name: "book", ready: "Fine-tune a model", asserted: false },
  { site: "app", path: "/sessions/", name: "sessions", ready: "Sessions" },
  { site: "app", path: "/files/", name: "files", ready: "My files", asserted: false },
  { site: "app", path: "/credit/", name: "credit", ready: "Credit" },
  { site: "host", path: "/", name: "host home", ready: "Demand for your GPU" },
  { site: "host", path: "/laptops/", name: "laptops", ready: "Add a laptop", short: true },
  { site: "host", path: "/earnings/", name: "earnings", ready: "Rented this week" },
  { site: "host", path: "/payouts/", name: "payouts", ready: "Next payout", short: true },
  { site: "host", path: "/help/", name: "host help", ready: "The Windows app", short: true },
];

/** The share of the first screen beside the sidebar that's content, by the rule above. */
async function fullness(page: Page): Promise<{ screen: number; content: number }> {
  return page.evaluate(
    ({ columns, rows }) => {
      const sidebar = document.querySelector("aside")?.getBoundingClientRect().right ?? 0;
      const width = window.innerWidth - sidebar;
      const height = window.innerHeight;
      const isContent = (start: Element | null): boolean => {
        for (let at = start; at && at !== document.body; at = at.parentElement) {
          if (at.tagName === "MAIN" || at.id === "root") {
            return false;
          }
          const style = getComputedStyle(at);
          const painted =
            style.backgroundColor !== "rgba(0, 0, 0, 0)" && style.backgroundColor !== "transparent";
          if (at.hasAttribute("data-tile") || at.matches("section[aria-labelledby]") || painted) {
            return true;
          }
          if (
            /^(H[1-6]|P|A|BUTTON|LI|TABLE|TR|TD|TH|INPUT|LABEL|SUMMARY|SVG|SPAN|CODE|PRE|DL|DT|DD)$/.test(
              at.tagName,
            )
          ) {
            return true;
          }
        }
        return false;
      };
      let filled = 0;
      let last = 1;
      for (let row = 0; row < rows; row++) {
        for (let column = 0; column < columns; column++) {
          const x = sidebar + ((column + 0.5) * width) / columns;
          const y = ((row + 0.5) * height) / rows;
          if (isContent(document.elementFromPoint(x, y))) {
            filled += 1;
            last = row + 1;
          }
        }
      }
      return { screen: filled / (columns * rows), content: filled / (columns * last) };
    },
    { columns: COLUMNS, rows: ROWS },
  );
}

const figures: Record<string, number> = {};

for (const screen of PAGES) {
  test(`${screen.name} is full at 1440 x 900`, async ({ page }, info) => {
    test.skip(info.project.name !== "screens-laptop-light", "measured once, at the laptop's size");
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.clock.setFixedTime(data.NOW);
    await fakeApi(page, screen.site === "host" ? hostApi() : renterApi());
    const origin = screen.site === "host" ? HOST_URL : "";
    await signIn(page, "asha", screen.path, origin);
    await expect(page.getByText(screen.ready).first()).toBeVisible({ timeout: 10_000 });
    // Once what arrives after the paint has.
    await page.waitForTimeout(1500);
    const measured = await fullness(page);
    const share = screen.short ? measured.content : measured.screen;
    figures[`${screen.site} ${screen.path}`] = Math.round(measured.screen * 100);
    console.log(
      `full: ${screen.site} ${screen.path} (${screen.name}) ${Math.round(measured.screen * 100)}% of the first screen, ${Math.round(measured.content * 100)}% down to its last thing`,
    );
    if (screen.asserted !== false) {
      expect(
        share,
        `${screen.name}: ${Math.round(share * 100)}% ${screen.short ? "down to its last thing" : "of the first screen"} is content`,
      ).toBeGreaterThanOrEqual(LEAST);
    }
  });
}

test.afterAll(() => {
  const path = process.env.E2E_FULL_REPORT;
  if (path && Object.keys(figures).length > 0) {
    writeFileSync(path, `${JSON.stringify(figures, null, 2)}\n`);
  }
});
