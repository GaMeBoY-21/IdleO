import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as trust from "./fixtures-trust";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * Account → Reports, and a refunded report in the credit history (ADR 0028), every state, light and dark, phone and
 * laptop: zero axe violations, no console errors. The API answers from fixtures.
 */

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me(), etag: '"3"' },
  "/v1/me/notifications": { json: data.notificationChoices() },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.refunded.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.refunded.sessions) },
  "/v1/disputes": { json: trust.disputesPage() },
  ...overrides,
});

const reports = (page: Page) => region(page, "reports-title");
/** Our reason for the newest report, as the fixture has it. */
const slowReason = trust.disputeClosed.resolutionReason!;

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

test.describe("Reports", () => {
  test("lists each report, newest first, with where it stands and our reason", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "ravi", "/account/reports/");
    const items = reports(page).getByRole("listitem");
    await expect(items).toHaveCount(2);
    // What each was about, where it stands (and what came back), and our reason.
    await expect(items.nth(0)).toContainText(words("It was slow"));
    await expect(items.nth(0)).toContainText(words("Report resolved, no refund"));
    await expect(items.nth(0)).toContainText(slowReason);
    await expect(items.nth(1)).toContainText(words("The output was wrong"));
    await expect(items.nth(1)).toContainText(words("Report resolved: ₹1.00 refunded"));
    await expect(items.nth(1)).toContainText(trust.disputeRefunded.resolutionReason!);
    await expectAccessible(page);
    await capture(page, info, "reports");
  });

  test("opens the session a report is about", async ({ page }) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/sessions/[^/]+": { json: data.reportedSession },
        "/v1/sessions/[^/]+/events": {
          events: `event: session\ndata: ${JSON.stringify(data.reportedSession)}\n\n`,
        },
        "/v1/sessions/[^/]+/rating": { json: trust.ratingOpen(data.reportedSession) },
        "/v1/sessions/[^/]+/outputs": { json: data.outputs },
        "/v1/uploads/[^/]+": { json: data.sessionUpload },
      }),
    );
    await signIn(page, "ravi", "/account/reports/");
    await linkTo(reports(page), `/session/?id=${data.reportedSession.id}`).click();
    await expect(page).toHaveURL(new RegExp(`/session/\\?id=${data.reportedSession.id}$`));
  });

  test("an open report says we'll reply within 2 days", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({ "/v1/disputes": { json: trust.disputesPage([trust.disputeOpen(data.failed)]) } }),
    );
    await signIn(page, "ravi", "/account/reports/");
    // What we promise, word for word.
    await expect(reports(page)).toContainText(words("Your report is open"));
    await expect(
      page.getByText(words("A person reads every report. We'll reply within 2 days.")),
    ).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "reports-open");
  });

  test("is reached from Account", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "ravi", "/account/");
    await linkTo(page, "/account/reports/").filter({ visible: true }).first().click();
    await expect(page).toHaveURL(/\/account\/reports\/$/);
    await expect(reports(page)).toBeVisible();
  });

  test("while the reports load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/disputes": "hold" }));
    await signIn(page, "ravi", "/account/reports/");
    await expect(reports(page).getByRole("status")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "reports-loading");
  });

  test("when they can't be loaded, with a retry that works", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/disputes": { status: 503 } }));
    await signIn(page, "ravi", "/account/reports/");
    await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "reports-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, signedIn());
    await page.getByTestId("error").getByRole("button").click();
    await expect(page.getByText(slowReason)).toBeVisible();
  });

  test("with no reports yet", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/disputes": { json: trust.disputesPage([]) } }));
    await signIn(page, "ravi", "/account/reports/");
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "reports-empty");
  });

  test("keeps the reports and says so when a refresh fails", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/disputes": (call) => (call === 1 ? { json: trust.disputesPage() } : { status: 503 }),
      }),
    );
    await signIn(page, "ravi", "/account/reports/");
    await expect(page.getByText(slowReason)).toBeVisible();
    await page.clock.setFixedTime(new Date(data.NOW.getTime() + 10 * 60_000));
    await page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")));
    await expect(page.getByTestId("stale")).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText(slowReason)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "reports-stale");
  });
});

test.describe("the credit history", () => {
  test("shows a refund after a report as a credit, linked to its session", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/wallet/transactions": { json: data.history(0, data.refunded) },
      }),
    );
    await signIn(page, "ravi", "/credit/");
    const link = linkTo(page, `/session/?id=${data.reportedSession.id}`).filter({ visible: true });
    // Its session has two rows, the charge and the refund: the refund is the one that adds.
    await expect(page.getByRole("row").filter({ has: link }).filter({ hasText: "+₹1.00" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "credit-report-refund");
  });
});
