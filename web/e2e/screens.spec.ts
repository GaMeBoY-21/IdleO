import { expect, test } from "@playwright/test";
import * as data from "./fixtures";
import * as publicData from "./fixtures-public";
import * as credit from "./fixtures-credit";
import { HOST_URL } from "./sites";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  onPhone,
  region,
  signIn,
  words,
  type Answer,
} from "./support";

/**
 * Every screen in every state (web/DESIGN.md "States"), in light and dark, on a phone and a laptop: zero axe
 * violations, compared with its visual baseline, and pictured for the UI review when UI_REVIEW_DIR is set.
 * The API answers from fixtures; sign-in goes through the local sign-in server.
 */

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me() },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.asha.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  // Home's month and the typical prices its services' costs come from (ADR 0058).
  "/v1/usage": { json: data.usageOf(data.asha.sessions) },
  "/v1/public/availability": { json: publicData.availability() },
  // The Credit page's money-in tiles (ADR 0039; their own states are credit-screens.spec.ts's).
  "/v1/wallet/billing-details": { json: credit.billingDetails },
  "/v1/wallet/invoices": { json: credit.invoices },
  "/v1/wallet/refund-requests": { json: credit.noRefunds },
  ...overrides,
});

let consoleErrors: string[] = [];

test.beforeEach(async ({ page }) => {
  consoleErrors = [];
  // Hydration mismatches and uncaught errors show here; a failed fixture request is expected in the error states.
  page.on("console", (message) => {
    if (message.type() === "error" && !message.text().startsWith("Failed to load resource")) {
      consoleErrors.push(message.text());
    }
  });
  page.on("pageerror", (error) => consoleErrors.push(error.message));
  await page.clock.setFixedTime(data.NOW);
});

test.afterEach(() => {
  expect(consoleErrors, "console errors").toEqual([]);
});

test.describe("signing in", () => {
  test("sign-in", async ({ page }, info) => {
    await page.goto("/sign-in/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    // The large buttons at the foot of a flow are 44 px on a phone (a touch screen) and 40 px on a laptop (web/DESIGN.md).
    const large = await page.getByTestId("google").boundingBox();
    expect(large!.height).toBe(page.viewportSize()!.width < 768 ? 44 : 40);
    await expectAccessible(page);
    await capture(page, info, "sign-in");
  });

  test("sign-in after the session expired", async ({ page }, info) => {
    await page.goto("/sign-in/?expired=1");
    await expect(page.getByTestId("expired")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "sign-in-expired");
  });

  test("sign-in with an invalid address", async ({ page }, info) => {
    await page.goto("/sign-in/");
    const form = page.getByTestId("email-form");
    await form.getByRole("textbox").fill("not-an-address");
    await form.getByRole("button").click();
    await expect(form.getByRole("textbox")).toHaveAttribute("aria-invalid", "true");
    await expect(page).toHaveURL(/\/sign-in\/$/);
    await expectAccessible(page);
    await capture(page, info, "sign-in-invalid-email");
  });

  test("welcome, on a new account's first sign-in", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me": { json: data.me(data.NOW.toISOString()) },
        "/v1/wallet": { json: data.fresh.wallet },
        "/v1/sessions": { json: { sessions: [] } },
      }),
    );
    await page.goto("/sign-in/");
    const form = page.getByTestId("email-form");
    await form.getByRole("textbox").fill("asha-new@example.com");
    await form.getByRole("button").click();
    await page.waitForURL("**/welcome/");
    await expect(page.getByRole("main")).toContainText("₹500.00");
    await expect(page.getByTestId("choose-what-to-run")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "welcome");
  });
});

test.describe("home", () => {
  test("with live and recent sessions", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    const live = data.asha.sessions.find((session) => session.state === "RUNNING")!;
    if (onPhone(info)) {
      // The live session is the dark tile: what it's doing and on which GPU, the time, and what it has cost.
      const running = linkTo(page, `/session/?id=${live.id}`);
      await expect(running).toContainText(words("Fine-tuning on RTX 4080 Laptop"));
      await expect(running).toContainText(words("₹3.08 so far"));
      // The last setup of a service that is offered is lavender (never a test job), credit is white.
      await expect(page.getByRole("main").locator('a[href*="from="]')).toContainText(
        words("Fine-tuning · 6 min 10 s"),
      );
      await expect(linkTo(page.getByRole("main"), "/sessions/").filter({ visible: true })).toHaveCount(1);
    } else {
      // On a laptop the live session is the first row of the recent sessions, Running, with its cost so far and Open;
      // Run again is only for a service that is offered (the recent sessions are where a setup is booked again). Which
      // GPUs are online is Book's, not Home's.
      const recent = region(page, "recent-title").getByRole("table");
      const row = recent.getByRole("row").filter({ has: page.locator('[data-state="RUNNING"]') });
      await expect(row).toContainText(words("RTX 4080 Laptop"));
      await expect(row).toContainText(words("₹3.08 so far"));
      await expect(linkTo(row, `/session/?id=${live.id}`).first()).toBeVisible();
      await expect(recent.locator('a[href*="from="]').first()).toBeVisible();
      const diagnostics = data.templates.services.find((service) => service.id === "diagnostics")!;
      await expect(
        recent.getByRole("row").filter({ hasText: diagnostics.name }).locator('a[href*="from="]'),
      ).toHaveCount(0);
      await expect(linkTo(region(page, "recent-title"), "/sessions/")).toBeVisible();
      await expect(region(page, "free-gpus")).toHaveCount(0);
      await expect(region(page, "credit-title")).toContainText("₹462.12");
      await expect(region(page, "usage-title")).toBeVisible();
    }
    // Each service opens Book at it.
    await expect(linkTo(page, "/book/?service=fine-tune")).toBeVisible();
    await expect(linkTo(page, "/book/?service=run-code")).toBeVisible();
    if (onPhone(info)) {
      await expect(linkTo(page.getByRole("main"), "/credit/")).toContainText("₹462.12");
    }
    // No hosting on the renter app (ADR 0058): the host site is one quiet link in the account menu.
    await expect(page.locator(`a[href^="${HOST_URL}"]`)).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "home");
  });

  test("while loading", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet": "hold", "/v1/sessions": "hold" }));
    await signIn(page, "asha");
    await expect(page.getByTestId("loading")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "home-loading");
  });

  test("for a new renter: the services, and nothing to book again", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({ "/v1/wallet": { json: data.fresh.wallet }, "/v1/sessions": { json: { sessions: [] } } }),
    );
    await signIn(page, "asha");
    // On a phone, with nothing running, the question is the first tile and the services are inside it; on a laptop the
    // services are the cards under the question.
    const question = region(page, onPhone(info) ? "question" : "services-title");
    await expect(question.getByRole("link")).toHaveCount(2);
    await expect(page.getByRole("main").locator('a[href*="from="]')).toHaveCount(0);
    await expect(linkTo(page.getByRole("main"), "/sessions/")).toHaveCount(0);
    // A new renter is welcomed, with the three steps to a first job, and no empty tiles of zeros.
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(region(page, "first-run-title")).toBeVisible();
    await expect(region(page, "recent-title")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "home-empty");
  });

  test("when the API can't be reached", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet": { status: 503 }, "/v1/sessions": { status: 503 } }));
    await signIn(page, "asha");
    await expect(page.getByTestId("error").first()).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "home-error");
  });

  test("with stale figures after a failed refresh", async ({ page }, info) => {
    const failures = { sessions: 0, wallet: 0 };
    const once = (json: unknown, key: keyof typeof failures) => (call: number) => {
      if (call === 1) {
        return { json };
      }
      failures[key]++;
      return { status: 503 };
    };
    await fakeApi(
      page,
      signedIn({
        "/v1/sessions": once(data.sessionsPage(data.asha.sessions), "sessions"),
        "/v1/wallet": once(data.asha.wallet, "wallet"),
      }),
    );
    await signIn(page, "asha");
    // The credit and the sessions refresh on their own timers: wait for both to have failed, then there's still
    // one notice, at the top, and nothing says "Live".
    await expect
      .poll(() => Math.min(failures.sessions, failures.wallet), { timeout: 30_000 })
      .toBeGreaterThan(0);
    await expect(page.getByTestId("stale")).toHaveCount(1);
    await expect(page.getByTestId("live")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "home-stale");
  });

  test("with credit running low", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/wallet": { json: data.low.wallet },
        "/v1/sessions": { json: data.sessionsPage(data.low.sessions) },
      }),
    );
    await signIn(page, "asha");
    await expect(page.getByTestId("low-credit")).toContainText(words("Credit is low."));
    await expectAccessible(page);
    await capture(page, info, "home-low-credit");
  });

  test("with the user menu open", async ({ page }, info) => {
    test.skip(!onPhone(info), "on a laptop the avatar is a link to Account, which holds the menu's choices");
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await page.getByTestId("account-menu").filter({ visible: true }).click();
    await expect(page.getByTestId("sign-out")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "home-user-menu");
  });
});

test.describe("the sidebar", () => {
  test("has six destinations, the credit, Go to, the bell, and the account's menu at the foot", async ({
    page,
  }, info) => {
    test.skip(onPhone(info), "the sidebar is from 768 px");
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    const tabs = page.getByTestId("sidebar-nav");
    await expect(tabs.getByRole("link")).toHaveCount(6);
    const hrefs = await tabs
      .getByRole("link")
      .evaluateAll((links) => links.map((link) => link.getAttribute("href")));
    expect(hrefs).toEqual(["/", "/book/", "/sessions/", "/files/", "/credit/", "/messages/"]);
    await expect(linkTo(tabs, "/")).toHaveAttribute("aria-current", "page");
    // The credit is the top bar's chip, beside Go to (the command palette) and the bell.
    await expect(page.getByTestId("credit-chip")).toHaveAttribute("href", "/credit/");
    await expect(page.getByTestId("credit-chip")).toContainText("₹462.12");
    await expect(page.locator("button[aria-keyshortcuts]")).toBeVisible();
    // The account at the foot opens its menu: Account, Appearance, the other site, Sign out.
    await page.getByTestId("account-menu").filter({ visible: true }).click();
    const menu = page.getByRole("menu");
    await expect(linkTo(menu, "/account/")).toHaveAttribute("role", "menuitem");
    await expect(menu.getByRole("menuitemradio")).toHaveCount(3);
    await expect(menu.getByTestId("sign-out")).toBeVisible();
    await linkTo(menu, "/account/").click();
    await expect(page).toHaveURL(/\/account\/$/);
    await expectAccessible(page);
  });
});

test.describe("credit", () => {
  test("history, a page at a time", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({ "/v1/wallet/transactions": (call) => ({ json: data.history(call === 1 ? 0 : 1) }) }),
    );
    await signIn(page, "asha", "/credit/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(region(page, "credit-title")).toContainText("₹462.12");
    await expect(page.getByTestId("show-more")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "credit");
    const rows = region(page, "history-title").getByRole("row");
    const first = await rows.count();
    await page.getByTestId("show-more").click();
    await expect(page.getByTestId("show-more")).toHaveCount(0);
    await expect.poll(() => rows.count()).toBeGreaterThan(first);
  });

  test("with no credit yet", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/wallet": { json: data.none.wallet },
        "/v1/wallet/transactions": { json: { entries: [], nextCursor: null } },
      }),
    );
    await signIn(page, "asha", "/credit/");
    await expect(region(page, "history-title").getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "credit-empty");
  });

  test("when the history can't load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet/transactions": { status: 500 } }));
    await signIn(page, "asha", "/credit/");
    await expect(region(page, "history-title").getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "credit-error");
  });
});

test.describe("the rest", () => {
  test("a page that doesn't exist", async ({ page }, info) => {
    await page.goto("/no-such-page/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(linkTo(page.getByRole("main"), "/")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "not-found");
  });
});
