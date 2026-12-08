import { expect, test, type TestInfo } from "@playwright/test";
import * as data from "./fixtures";
import { open, PLACES, SETTLE, type State } from "./places";
import { recordLayoutShifts } from "./support";
import { review } from "./ui-review-capture";

/**
 * The UI review's sweep (web/e2e/ui-review.ts): every page of every site, in each state its data can be in (e2e/places.ts),
 * at the project's width and theme, pictured and checked by e2e/ui-audit.ts. Only when UI_REVIEW_DIR is set; it gates
 * nothing.
 */
test.skip(!process.env.UI_REVIEW_DIR, "only for the UI review (UI_REVIEW_DIR)");

const STATES = (process.env.UI_REVIEW_STATES ?? "full,loading,empty,error,long,many").split(",") as State[];

for (const place of PLACES) {
  for (const state of STATES) {
    // A signed-out page has no data to be in a state but its own live figures: only the website's have any.
    if (place.signedOut && place.site !== "website" && state !== "full") {
      continue;
    }
    test(`${place.site} ${place.path} ${state}`, async ({ page }, info: TestInfo) => {
      await page.clock.setFixedTime(data.NOW);
      const shifts = await recordLayoutShifts(page);
      await open(page, place, state);
      await expect(page.locator("body")).not.toBeEmpty();
      await page.waitForTimeout(SETTLE[state]);
      await review(page, info, {
        site: place.site,
        screen: place.screen,
        path: place.path,
        state,
        shifts: state === "loading" ? undefined : (await shifts()).total,
        axe: state === "full",
      });
    });
  }
}
