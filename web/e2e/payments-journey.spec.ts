import { expect, test, type Locator, type Page } from "@playwright/test";
import { readFileSync, writeFileSync } from "node:fs";
import { expectAccessible, region, signIn, watchConsole, words } from "./support";

/**
 * Money in on the real stack (ADR 0039, scripts/e2e/agent-online.sh): E2E_PAYMENTS_USER, who has no free credit,
 * gives their state, adds ₹500 through the fake Razorpay's Checkout (test UPI; the fake sends Razorpay's webhooks to
 * the control plane) and is told it was added only once the server has it, downloads the receipt, sees a payment
 * fail, waits through a confirmation Razorpay is slow with, and asks for ₹200 back. The seconds from pressing Pay to
 * "added", and the payment's ids, go to E2E_PAYMENTS_REPORT for the script's checks. Found by test id, region and
 * link address, never by the screen's words (web/README.md "Browser tests").
 */
const who = process.env.E2E_PAYMENTS_USER ?? "";
const report = process.env.E2E_PAYMENTS_REPORT ?? "";

test.describe.configure({ mode: "serial" });

let finish: () => void;
test.beforeEach(({ page }) => {
  finish = watchConsole(page);
});
test.afterEach(() => finish());

async function openCredit(page: Page) {
  await signIn(page, who, "/credit/");
  await expect(region(page, "credit-title")).toBeVisible();
}

/** The figure at the top of Credit: all of it bought here, so nothing under it says so again (CreditCard's breakdown). */
const available = (page: Page): Locator => region(page, "credit-title").getByTestId("available");

/** Where the payment stands: its `data-step` is the client's, and what it says the server's. */
const payment = (page: Page): Locator => page.getByTestId("payment");

/** Pays a pack of `rupees` in the fake Checkout, which ends it as `outcome` ("captured" or "failed"). */
async function pay(page: Page, rupees: number, outcome: "captured" | "failed") {
  await page.getByTestId(`pack-${rupees * 100}`).click();
  await page.getByTestId("pay").click();
  const checkout = page.locator("[data-fake-checkout]");
  await expect(checkout).toBeVisible({ timeout: 15_000 });
  await checkout.locator(`button[data-outcome="${outcome}"][data-method="upi"]`).click();
}

const results: Record<string, unknown> = {};

test("adds ₹500 by test UPI, said only once the server has it, with its receipt", async ({ page }) => {
  await openCredit(page);
  // The state for the receipt is asked beside Pay the first time, and saved as the renter pays.
  await page.getByTestId("state").selectOption("29");

  const pressed = Date.now();
  await pay(page, 500, "captured");
  await expect(payment(page)).toHaveAttribute("data-step", "added", { timeout: 30_000 });
  results.secondsToCredit = (Date.now() - pressed) / 1000;
  await expect(payment(page)).toContainText("₹500.00");
  await expect(available(page)).toContainText("₹500.00");
  await expectAccessible(page);

  const receipt = page.getByTestId("download-document").first();
  await expect(receipt).toBeVisible({ timeout: 15_000 });
  const [download] = await Promise.all([page.waitForEvent("download"), receipt.click()]);
  const pdf = readFileSync(await download.path());
  expect(pdf.subarray(0, 5).toString()).toBe("%PDF-");
  results.receipt = download.suggestedFilename();
});

test("a payment that fails says why and adds nothing", async ({ page }) => {
  await openCredit(page);
  await pay(page, 100, "failed");
  await expect(payment(page)).toHaveAttribute("data-step", "failed", { timeout: 15_000 });
  await expect(payment(page)).toHaveRole("alert");
  await expect(available(page)).toContainText("₹500.00");
});

test("a confirmation Razorpay is slow with says so, keeps checking, and adds it once it's in", async ({
  page,
}) => {
  await openCredit(page);
  // The server's answers to this page are held back for 12 s, as if Razorpay were slow: the confirmation waits, and
  // every look at the top-up says pending, though the webhook credits it meanwhile.
  const until = Date.now() + 12_000;
  await page.route(/\/v1\/wallet\/topups\/[^/]+\/confirm$/, async (route) => {
    await new Promise((resolve) => setTimeout(resolve, Math.max(0, until - Date.now())));
    await route.continue();
  });
  await page.route(/\/v1\/wallet\/topups\/[^/]+$/, async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { status: string };
    await route.fulfill({ response, json: Date.now() < until ? { ...body, status: "pending" } : body });
  });
  await pay(page, 100, "captured");
  await expect(payment(page)).toHaveAttribute("data-slow", "true", { timeout: 15_000 });
  await expect(payment(page)).toContainText(words(/taking longer than usual to confirm it/));
  await expect(payment(page)).toHaveAttribute("data-step", "added", { timeout: 30_000 });
  await expect(payment(page)).toContainText("₹100.00");
  await expect(available(page)).toContainText("₹600.00");
});

test("asks for ₹200 of the bought credit back", async ({ page }) => {
  await openCredit(page);
  await page.getByTestId("ask-refund").click();
  const refund = region(page, "refund-title");
  await refund.getByRole("spinbutton").fill("200");
  await refund.getByRole("textbox").fill("end-to-end refund request");
  await page.getByTestId("send-refund").click();
  await expect(page.getByTestId("send-refund")).toHaveCount(0);
  const latest = refund.getByTestId("latest-refund");
  await expect(latest).toHaveAttribute("data-status", "requested");
  await expect(latest).toContainText("₹200.00");
  await expectAccessible(page);
  if (report) {
    writeFileSync(report, `${JSON.stringify(results, null, 2)}\n`);
  }
});
