import { expect, test } from "@playwright/test";
import * as data from "./fixtures";
import * as publicData from "./fixtures-public";
import * as credit from "./fixtures-credit";
import { capture, expectAccessible, fakeApi, onPhone, signIn, type Answer } from "./support";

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
    await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
    // The large buttons at the foot of a flow are 44 px on a phone (a touch screen) and 40 px on a laptop (web/DESIGN.md).
    const large = await page.getByRole("button", { name: "Continue with Google" }).boundingBox();
    expect(large!.height).toBe(page.viewportSize()!.width < 768 ? 44 : 40);
    await expectAccessible(page);
    await capture(page, info, "sign-in");
  });

  test("sign-in after the session expired", async ({ page }, info) => {
    await page.goto("/sign-in/?expired=1");
    await expect(page.getByText("Your sign-in has expired")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "sign-in-expired");
  });

  test("sign-in with an invalid address", async ({ page }, info) => {
    await page.goto("/sign-in/");
    await page.getByLabel("Email", { exact: true }).fill("not-an-address");
    await page.getByRole("button", { name: "Email me a sign-in link" }).click();
    await expect(page.getByText("That doesn't look like an email address.")).toBeVisible();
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
    await page.getByLabel("Email", { exact: true }).fill("asha-new@example.com");
    await page.getByRole("button", { name: "Email me a sign-in link" }).click();
    await page.waitForURL("**/welcome/");
    await expect(page.getByText("₹500.00")).toBeVisible();
    await expect(page.getByRole("button", { name: "Choose what to run" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "welcome");
  });
});

test.describe("home", () => {
  test("with live and recent sessions", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await expect(
      page.getByRole("heading", {
        level: 1,
        name: onPhone(info) ? "What do you want to run?" : "Home",
        exact: true,
      }),
    ).toBeVisible();
    if (onPhone(info)) {
      // The live session is the dark tile: what it's doing and on which GPU, the time, and what it has cost.
      const running = page.getByRole("link", { name: /^Running now/ });
      await expect(running).toContainText("Fine-tuning on RTX 4080 Laptop");
      await expect(running).toContainText("₹3.08 so far");
      // The last setup of a service that is offered is lavender (never a test job), credit is white.
      await expect(page.getByRole("link", { name: /^Book again/ })).toContainText("Fine-tuning · 6 min 10 s");
      await expect(page.getByRole("link", { name: "All sessions" }).first()).toBeVisible();
    } else {
      // On a laptop the live session is the first row of the recent sessions, Running, with its cost so far and Open;
      // Run again is only for a service that is offered (the recent sessions are where a setup is booked again). Which
      // GPUs are online is Book's, not Home's.
      const recent = page.getByRole("table", { name: "Recent sessions" });
      const live = recent.getByRole("row").filter({ hasText: "Running" });
      await expect(live).toContainText("RTX 4080 Laptop");
      await expect(live).toContainText("₹3.08 so far");
      await expect(live.getByRole("link", { name: /^Open/ })).toHaveAttribute("href", /\/session\/\?id=/);
      await expect(recent.getByRole("link", { name: /^Run again/ }).first()).toHaveAttribute("href", /from=/);
      await expect(recent.getByRole("row").filter({ hasText: "Diagnostics" })).not.toContainText("Run again");
      await expect(page.getByRole("link", { name: "All sessions" })).toHaveAttribute("href", "/sessions/");
      await expect(page.getByRole("region", { name: "GPUs online now" })).toHaveCount(0);
      await expect(page.getByRole("region", { name: "Credit" })).toContainText("₹462.12");
      await expect(page.getByRole("region", { name: "This month" })).toBeVisible();
    }
    // Each service opens Book at it.
    await expect(page.locator('a[href="/book/?service=fine-tune"]')).toContainText("Fine-tune a model");
    await expect(page.locator('a[href="/book/?service=run-code"]')).toContainText("Run your code");
    if (onPhone(info)) {
      await expect(page.getByRole("main").getByRole("link", { name: /^Credit/ })).toContainText("₹462.12");
    }
    // No hosting on the renter app (ADR 0058): the host site is one quiet link in the account menu.
    await expect(page.getByRole("link", { name: /^(For gamers|Earn)/ })).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "home");
  });

  test("while loading", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet": "hold", "/v1/sessions": "hold" }));
    await signIn(page, "asha");
    await expect(page.getByRole("status", { name: "Loading" })).toBeVisible();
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
    const question = onPhone(info)
      ? page.getByRole("region", { name: "What do you want to run?" })
      : page.getByRole("region", { name: "Services" });
    await expect(question.getByRole("link")).toHaveCount(2);
    await expect(page.getByRole("link", { name: /^Book again/ })).toHaveCount(0);
    await expect(page.getByRole("link", { name: "All sessions" })).toHaveCount(0);
    // A new renter is welcomed, with the three steps to a first job, and no empty tiles of zeros.
    await expect(page.getByRole("heading", { level: 1, name: "Welcome to IdleO" })).toBeVisible();
    await expect(page.getByRole("region", { name: "Get started" })).toBeVisible();
    await expect(page.getByRole("region", { name: "Recent sessions" })).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "home-empty");
  });

  test("when the API can't be reached", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet": { status: 503 }, "/v1/sessions": { status: 503 } }));
    await signIn(page, "asha");
    await expect(page.getByText(/couldn't load your sessions/)).toBeVisible({ timeout: 15_000 });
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
    await expect(page.getByText(/Couldn't refresh/)).toHaveCount(1);
    await expect(page.getByText(/Live/)).toHaveCount(0);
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
    await expect(page.getByText("Credit is low.", { exact: false })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "home-low-credit");
  });

  test("with the user menu open", async ({ page }, info) => {
    test.skip(!onPhone(info), "on a laptop the avatar is a link to Account, which holds the menu's choices");
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await page.getByRole("button", { name: "More" }).click();
    await expect(page.getByRole("menuitem", { name: "Sign out" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "home-user-menu");
  });
});

test.describe("the sidebar", () => {
  test("has five destinations, the credit, Go to, the bell, and the account's menu at the foot", async ({
    page,
  }, info) => {
    test.skip(onPhone(info), "the sidebar is from 768 px");
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    const tabs = page.getByRole("navigation", { name: "Main" });
    await expect(tabs.getByRole("link")).toHaveText(["Home", "Book a GPU", "Sessions", "My files", "Credit"]);
    await expect(tabs.getByRole("link", { name: "Home" })).toHaveAttribute("aria-current", "page");
    // The credit is the top bar's chip, beside Go to (the command palette) and the bell.
    await expect(page.getByRole("link", { name: "Credit, ₹462.12" })).toHaveAttribute("href", "/credit/");
    await expect(page.getByRole("button", { name: /^Go to/ })).toBeVisible();
    // The account at the foot opens its menu: Account, Appearance, the other site, Sign out.
    await page.getByRole("button", { name: "Asha, account and settings" }).click();
    const menu = page.getByRole("menu");
    await expect(menu.getByRole("menuitem", { name: "Account" })).toHaveAttribute("href", "/account/");
    await expect(menu.getByRole("menuitemradio")).toHaveText(["Match my device", "Light", "Dark"]);
    await expect(menu.getByRole("menuitem", { name: "Sign out" })).toBeVisible();
    await menu.getByRole("menuitem", { name: "Account" }).click();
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
    await expect(page.getByRole("heading", { name: "Credit", level: 1 })).toBeVisible();
    await expect(page.getByText("Available", { exact: true })).toBeVisible();
    await expect(page.getByRole("main").getByText("₹462.12")).toBeVisible();
    await expect(page.getByRole("button", { name: "Show older" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "credit");
    await page.getByRole("button", { name: "Show older" }).click();
    await expect(page.getByRole("button", { name: "Show older" })).toHaveCount(0);
    await expect(page.getByText("Free credit", { exact: true }).first()).toBeVisible();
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
    await expect(page.getByText("No credit yet")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "credit-empty");
  });

  test("when the history can't load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/wallet/transactions": { status: 500 } }));
    await signIn(page, "asha", "/credit/");
    await expect(page.getByText(/couldn't load your credit history/)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "credit-error");
  });
});

test.describe("the rest", () => {
  test("a page that doesn't exist", async ({ page }, info) => {
    await page.goto("/no-such-page/");
    await expect(page.getByRole("heading", { name: "We can't find that page" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "not-found");
  });
});
