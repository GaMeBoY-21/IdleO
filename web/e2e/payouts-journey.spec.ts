import { expect, test } from "@playwright/test";
import { readFileSync } from "node:fs";
import { HOST_URL } from "./sites";
import { expectAccessible, region, signIn, watchConsole } from "./support";

// Payout details and earnings are the host site's (ADR 0058).
test.use({ baseURL: HOST_URL });

/**
 * Money out on the real stack (ADR 0040, scripts/e2e/agent-online.sh), in two steps the script runs around its own:
 *
 * - `verify`: E2E_PAYOUTS_USER, who owns machines that have earned, gives a PAN (the fake PAN check verifies it), checks
 *   a UPI ID through the fake RazorpayX, reads the name the bank has for it, and uses it.
 * - `paid`: after the script's payout run and a report refunded after it, Earnings shows the payout as paid, the
 *   refund as recovered, and the year's statement downloads as a PDF; changing the UPI ID then holds payouts, and the
 *   screen says so.
 * Found by field name, region and state, never by the screens' words (web/README.md "Browser tests").
 */
const who = process.env.E2E_PAYOUTS_USER ?? "";
const step = process.env.E2E_PAYOUTS_STEP ?? "verify";
/** The host's PAN and the name on it, which the fake PAN check verifies and the fake bank gives back for the UPI ID. */
const PAN = "ABCPE4321F";
const NAME = "Nikki Host";

test.describe.configure({ mode: "serial" });

let finish: () => void;
test.beforeEach(({ page }) => {
  finish = watchConsole(page);
});
test.afterEach(() => finish());

test("gives a PAN, checks a UPI ID with the bank's name for it, and uses it", async ({ page }) => {
  test.skip(step !== "verify");
  await signIn(page, who, "/payout-details/");
  const pan = region(page, "pan-title");
  await pan.locator('[name="pan"]').fill(PAN);
  await pan.locator('[name="name"]').fill(NAME);
  await pan.locator('button[type="submit"]').click();
  await expect(pan.locator("[data-state]")).toHaveAttribute("data-state", "verified");
  // Only its last four, beside the name.
  await expect(pan).toContainText(PAN.slice(-4));
  await expect(pan).toContainText(NAME);

  const upi = region(page, "upi-title");
  await upi.locator('[name="vpa"]').fill("e2e.host@okicici");
  await upi.locator('button[type="submit"]').click();
  // The name the bank has for it.
  await expect(upi.getByRole("status")).toContainText(NAME, { timeout: 15_000 });
  await expectAccessible(page);
  await page.getByTestId("use-upi").click();
  await expect(page.getByTestId("upi-in-use")).toHaveAttribute("data-state", "active");
  await expect(page.locator("main")).not.toContainText(PAN);
});

test("shows the payout paid, the refund recovered, and the year's statement", async ({ page }) => {
  test.skip(step !== "paid");
  // Payouts have their own tab on the host site (ADR 0058); the refund recovered is a line of the earnings.
  await signIn(page, who, "/payouts/");
  const history = region(page, "payout-history-title");
  await expect(history.locator('tr[data-state="processed"]').first()).toBeVisible({ timeout: 15_000 });
  await expectAccessible(page);
  const [download] = await Promise.all([
    page.waitForEvent("download"),
    region(page, "statement-title").locator('button[data-format="pdf"]').click(),
  ]);
  expect(
    readFileSync(await download.path())
      .subarray(0, 5)
      .toString(),
  ).toBe("%PDF-");
  await page.goto("/earnings/");
  await expect(
    region(page, "history-title").locator('tr[data-kind="recovered_after_payout"]').first(),
  ).toBeVisible();
});

test("changing the UPI ID holds payouts, and the screen says so", async ({ page }) => {
  test.skip(step !== "paid");
  await signIn(page, who, "/payout-details/");
  const upi = region(page, "upi-title");
  await upi.locator('[name="vpa"]').fill("e2e.changed@ybl");
  await upi.locator('button[type="submit"]').click();
  await expect(page.getByTestId("use-upi")).toBeVisible({ timeout: 15_000 });
  await page.getByTestId("use-upi").click();
  await expect(page.getByTestId("upi-in-use")).toHaveAttribute("data-state", "held");
  await expectAccessible(page);
});
