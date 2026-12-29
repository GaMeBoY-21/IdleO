import { expect, test, type Page } from "@playwright/test";
import { availability, classes, nobodyOnline } from "./fixtures-public";
import * as data from "./fixtures";
import * as support from "./fixtures-support";
import { HOST_URL } from "./sites";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  recordLayoutShifts,
  signInByCode,
  watchConsole,
  words,
} from "./support";

/**
 * The public pages (ADR 0029), signed out: every page with zero axe violations and no console errors, nothing moving
 * as the live figures arrive, the pricing states (loading, loaded, nobody online, error with retry, stale), the earnings
 * calculator, no app code loaded, the way from the landing page into the app, and the sitemap. Phone and laptop, light
 * and dark. The API answers from fixtures.
 */
const PAGES = [
  "/",
  "/rent/",
  "/pricing/",
  "/gpus/",
  "/earn/",
  "/docs/",
  "/docs/services/",
  "/docs/cli/",
  "/docs/sdk/",
  "/docs/api/",
  "/docs/api/schemas/",
  "/docs/hosting/",
  "/docs/faq/",
  "/terms/",
  "/privacy/",
  "/host-terms/",
  "/refunds/",
  "/contact/",
];

/** The website and the app have their own addresses (ADR 0029): every page here is on the website unless it says. */
const SITE = process.env.SITE_URL ?? "http://localhost:3002";
const APP = process.env.WEB_URL ?? "http://localhost:3000";
test.use({ baseURL: SITE });

/** The live prices, once an answer has filled them: `loaded` or `stale`. */
const pricesAre = (page: Page, state: "loaded" | "stale") =>
  page.locator(`[data-live-prices][data-state="${state}"] [data-role="status"]`);
const priceOf = (page: Page, gb: number) => page.locator(`[data-class-row="${gb}"] [data-role="price"]`);
const field = (page: Page, id: string) => page.locator(`#${id}`);
const contactForm = (page: Page) => page.locator("form[data-contact]");

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(new Date("2026-10-13T10:05:00Z"));
});
test.afterEach(() => finish());

for (const path of PAGES) {
  test(`${path} is accessible, readable at this width, and has its page's tags`, async ({ page }, info) => {
    await fakeApi(page, {
      "/v1/public/availability": { json: availability(10_000) },
      "/v1/public/contact": { json: support.contact() },
    });
    await page.goto(path);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    // The live figures have arrived, so axe sees the settled page.
    if (path === "/pricing/") {
      await expect(pricesAre(page, "loaded")).toBeVisible();
    }
    if (path === "/contact/" || path === "/privacy/") {
      await expect(page.locator('[data-grievance] [data-role="email"]')).toHaveText(
        support.contact().grievanceOfficer.email,
      );
    }
    await expectAccessible(page);
    await capture(page, info, `public-${path.replaceAll("/", "-").replace(/^-|-$/g, "")}`);
    await expect(page).toHaveTitle(/.{10,}/);
    for (const name of ["description", "og:title", "og:description"]) {
      const tag = page.locator(`meta[name="${name}"], meta[property="${name}"]`);
      await expect(tag, name).toHaveAttribute("content", /.{10,}/);
    }
    await expect(page.locator('link[rel="canonical"]')).toHaveAttribute("href", /\/$/);
  });
}

test.describe("what loads", () => {
  // /security/ has nothing live: /gpus/ did until it began to show the speeds measured on our hosts (ADR 0087).
  test("a page with nothing live loads only its small reading, vitals and Appearance scripts, nothing of the app, and calls only the status line's while open", async ({
    page,
  }) => {
    const requests: string[] = [];
    page.on("request", (request) => requests.push(new URL(request.url()).pathname));
    await page.goto("/security/");
    await page.waitForLoadState("networkidle");
    const scripts = requests.filter((path) => path.endsWith(".js"));
    expect(scripts.length).toBeGreaterThan(0);
    expect(
      scripts.every((path) =>
        /^\/site-assets\/(reading|copy|vitals|theme|painted|report|early-errors|privacy)[-.]/.test(path),
      ),
    ).toBe(true);
    expect(requests.filter((path) => path.startsWith("/assets/"))).toEqual([]);
    // The footer's status line (ADR 0056), once the page has loaded: nothing about the visitor.
    expect(requests.filter((path) => path.startsWith("/v1/"))).toEqual(["/v1/public/status"]);
  });

  test("a visit's vitals go to the control plane once the page is hidden (ADR 0036)", async ({ page }) => {
    const sent: string[] = [];
    await page.route("**/v1/vitals", async (route) => {
      sent.push(route.request().postDataBuffer()?.toString("utf8") ?? "");
      await route.fulfill({ status: 204 });
    });
    const reporter = page.waitForRequest(/\/site-assets\/report[-.]/);
    await page.goto("/gpus/");
    await reporter;
    await page.waitForLoadState("networkidle");
    // As when the visitor switches tab or leaves: the page is hidden, and what it measured goes.
    await page.evaluate(() => {
      Object.defineProperty(document, "visibilityState", { value: "hidden", configurable: true });
      document.dispatchEvent(new Event("visibilitychange"));
    });
    await expect.poll(() => sent.length).toBeGreaterThan(0);
    const batch = JSON.parse(sent[0]!) as { app: string; items: { type: string; route: string }[] };
    expect(batch.app).toBe("site");
    expect(batch.items.length).toBeGreaterThan(0);
    expect(batch.items.every((item) => item.route === "/gpus/")).toBe(true);
  });

  test("a visitor who asks not to be tracked sends nothing at all", async ({ page }) => {
    await page.addInitScript(() =>
      Object.defineProperty(navigator, "globalPrivacyControl", { get: () => true }),
    );
    const requests: string[] = [];
    page.on("request", (request) => requests.push(new URL(request.url()).pathname));
    await page.goto("/security/");
    await page.waitForLoadState("networkidle");
    await page.clock.runFor(5_000);
    await page.evaluate(() => {
      Object.defineProperty(document, "visibilityState", { value: "hidden", configurable: true });
      document.dispatchEvent(new Event("visibilitychange"));
    });
    expect(requests.filter((path) => /\/site-assets\/report[-.]/.test(path))).toEqual([]);
    // Only what every visitor reads, the status line, never a measurement.
    expect(requests.filter((path) => path.startsWith("/v1/"))).toEqual(["/v1/public/status"]);
  });

  test("pricing loads its own small scripts and their calls, nothing of the app", async ({ page }) => {
    await fakeApi(page, { "/v1/public/availability": { json: availability() } });
    const requests: string[] = [];
    page.on("request", (request) => requests.push(new URL(request.url()).pathname));
    await page.goto("/pricing/");
    await expect(pricesAre(page, "loaded")).toBeVisible();
    expect(
      requests.filter((path) => path.endsWith(".js")).every((path) => path.startsWith("/site-assets/")),
    ).toBe(true);
    expect(requests.filter((path) => path.startsWith("/assets/"))).toEqual([]);
    await expect.poll(() => requests.filter((path) => path === "/v1/public/status").length).toBe(1);
    expect(requests.filter((path) => path.startsWith("/v1/")).sort()).toEqual([
      "/v1/public/availability",
      "/v1/public/markets",
      "/v1/public/status",
    ]);
  });

  test("an old link to a schema in the API reference lands on the schemas' page", async ({ page }) => {
    await page.goto("/docs/api/#schema-SessionResponse");
    await expect(page).toHaveURL(/\/docs\/api\/schemas\/#schema-SessionResponse$/);
    await expect(page.locator("#schema-SessionResponse")).toBeVisible();
    // An operation's link stays where it was, and a type in an operation leads to the schemas' page.
    await page.goto("/docs/api/#op-sessionCreate");
    await expect(page).toHaveURL(/\/docs\/api\/#op-sessionCreate$/);
    await page.locator('a[href^="/docs/api/schemas/#schema-"]').first().click();
    await expect(page).toHaveURL(/\/docs\/api\/schemas\/#schema-/);
  });

  test("the sitemap lists every public page and robots.txt points at it", async ({ request }) => {
    const sitemap = await (await request.get("/sitemap.xml")).text();
    for (const path of PAGES) {
      expect(sitemap).toContain(`${path}</loc>`);
    }
    expect(await (await request.get("/robots.txt")).text()).toMatch(/Sitemap: .*\/sitemap\.xml/);
  });
});

test.describe("pricing", () => {
  test("shows the typical ranges while it waits, then the live ones in their place, each said to be so", async ({
    page,
  }) => {
    await fakeApi(page, { "/v1/public/availability": "hold" });
    await page.goto("/pricing/");
    // Nothing waits to be filled: the price table's typical figures are there from the first paint, said to be typical.
    const row = page.locator('[data-class-row="12"]');
    await expect(row.locator('[data-role="price"]')).toHaveText(words(/^₹[\d.]+–[\d.]+ an hour$/));
    // Prices said to be typical, once for them all, until live ones take their place.
    await expect(page.getByText(words(/^Typical prices, from our price table,/))).toBeVisible();
    const waiting = await row.boundingBox();

    await page.unrouteAll();
    await fakeApi(page, { "/v1/public/availability": { json: availability(10_000) } });
    await page.reload();
    await expect(priceOf(page, 12)).toHaveText(words("₹7.20–10.80 an hour"));
    await expect(row).toHaveAttribute("data-state", "live");
    expect(await row.boundingBox()).toEqual(waiting);
    // Under three hosts, only the typical range, and it says so.
    const eight = page.locator('[data-class-row="8"]');
    await expect(priceOf(page, 8)).toHaveText(words("₹4.80–8.40 an hour"));
    await expect(eight).toHaveAttribute("data-state", "typical");
    await expect(page.locator('[data-role="credit"]')).toContainText(
      words("New accounts start with ₹100.00 of credit."),
    );
  });

  test("works the examples from the catalog's minutes at the 12 GB class's range", async ({ page }) => {
    await fakeApi(page, { "/v1/public/availability": { json: availability() } });
    await page.goto("/pricing/");
    const quick = page.locator("[data-example]").first();
    // 15 minutes at 12 to 18 paise a minute.
    await expect(quick.locator('[data-role="cost"]')).toHaveText(words("₹1.80–2.70, typical"));
    await expect(page.locator("[data-example]").nth(1).locator('[data-role="cost"]')).toHaveText(
      words("₹5.40–8.10, typical"),
    );
  });

  test("with no host online says so once for them all, and shows the typical ranges", async ({ page }) => {
    await fakeApi(page, { "/v1/public/availability": { json: nobodyOnline() } });
    await page.goto("/pricing/");
    await expect(pricesAre(page, "loaded")).toHaveText(words(/no GPUs are online right now/));
    await expect(page.locator('[data-class-row] [data-role="kind"]:visible')).toHaveCount(0);
    await expect(priceOf(page, 16)).toHaveText(words("₹9.60–16.80 an hour"));
    await expect(page.locator('[data-class-row][data-state="typical"]')).toHaveCount(classes().length);
    await expectAccessible(page);
  });

  test("keeps the typical figures, said to be so, when it can't load, and tries again a minute later", async ({
    page,
  }, info) => {
    await page.clock.install({ time: new Date("2026-10-13T10:05:00Z") });
    let calls = 0;
    await fakeApi(page, {
      "/v1/public/availability": (call) => {
        calls = call;
        return call === 1 ? { status: 503 } : { json: availability() };
      },
    });
    await page.goto("/pricing/");
    await expect.poll(() => calls).toBe(1);
    const row = page.locator('[data-class-row="12"]');
    await expect(row.locator('[data-role="price"]')).toHaveText(words(/^₹[\d.]+–[\d.]+ an hour$/));
    await expect(page.getByText(words(/^Typical prices, from our price table,/))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "public-pricing-error");
    await page.clock.runFor(61_000);
    await expect(pricesAre(page, "loaded")).toBeVisible();
    await expect(priceOf(page, 12)).toHaveText(words("₹7.20–10.80 an hour"));
  });

  test("keeps the last figures and says when a refresh fails", async ({ page }) => {
    await page.clock.install({ time: new Date("2026-10-13T10:05:00Z") });
    await fakeApi(page, {
      "/v1/public/availability": (call) => (call === 1 ? { json: availability() } : { status: 503 }),
    });
    await page.goto("/pricing/");
    await expect(pricesAre(page, "loaded")).toBeVisible();
    await page.clock.runFor(61_000);
    await expect(pricesAre(page, "stale")).toBeVisible();
    await expect(priceOf(page, 12)).toHaveText(words("₹7.20–10.80 an hour"));
  });

  for (const path of ["/rent/", "/pricing/", "/earn/"]) {
    test(`${path} doesn't move while its figures arrive`, async ({ page }) => {
      await fakeApi(page, { "/v1/public/availability": { json: availability(10_000) } }, { delayMs: 400 });
      const shifts = await recordLayoutShifts(page);
      await page.goto(path);
      await page.waitForTimeout(1500);
      await page.waitForFunction(() => document.fonts.status === "loaded");
      const { total, sources } = await shifts();
      expect(total, `layout shifted by ${total}: ${sources.join(" | ")}`).toBe(0);
    });
  }
});

test.describe("the earnings calculator", () => {
  test("starts from the range for the chosen GPU and works the figures from whole paise", async ({
    page,
  }, info) => {
    await fakeApi(page, { "/v1/public/availability": { json: availability() } });
    await page.goto("/earn/");
    // 12 GB: the middle of ₹7.20–10.80, then 8 hours free, 20% rented, 80% kept.
    await expect(field(page, "calc-price")).toHaveValue("9.00");
    await expect(field(page, "calc-price-hint")).toHaveText(
      words("Hosts with a GPU this size ask: ₹7.20–10.80 an hour"),
    );
    await expect(page.locator('[data-role="per-day"]')).toHaveText("₹11.52");
    await expect(page.locator('[data-role="per-month"]')).toHaveText("₹345.60");
    // A promise about money: said word for word.
    await expect(page.getByText(words("Occupancy depends on demand; early on it may be low."))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "public-earn-calculated");

    await field(page, "calc-occupancy").selectOption("50");
    await expect(page.locator('[data-role="per-day"]')).toHaveText("₹28.80");
    await field(page, "calc-hours").fill("24");
    await expect(page.locator('[data-role="per-day"]')).toHaveText("₹86.40");
  });

  test("keeps a price the person typed when the GPU changes, and says when an input can't be used", async ({
    page,
  }) => {
    await fakeApi(page, { "/v1/public/availability": { json: availability() } });
    await page.goto("/earn/");
    await expect(field(page, "calc-price")).toHaveValue("9.00");
    await field(page, "calc-price").fill("6.60");
    await field(page, "calc-class").selectOption("8");
    await expect(field(page, "calc-price")).toHaveValue("6.60");
    await expect(field(page, "calc-price-hint")).toHaveText(
      words("Typically asked for a GPU this size: ₹4.80–8.40 an hour"),
    );
    await field(page, "calc-price").fill("six");
    await expect(page.locator('[data-role="per-day"]')).toHaveText("–");
    await expect(page.locator('[data-role="detail"]')).toHaveText(
      words("Enter a price, 1 to 24 hours, and a share to see an estimate."),
    );
  });
});

async function homeIsServed(page: Page) {
  await fakeApi(page, {
    "/v1/me": { json: data.me(), etag: '"3"' },
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  });
}

test.describe("the way into the app", () => {
  test("the website's front door, Get started, the app's sign-in on its own address, and the signed-in Home", async ({
    page,
  }) => {
    await homeIsServed(page);
    await page.goto("/");
    await linkTo(page, `${APP}/sign-in/?start=1`).first().click();
    await expect(page).toHaveURL(`${APP}/sign-in/?start=1`);
    // A new person is told so, in the screen's title, and can go back to the website.
    await expect(page.getByRole("heading", { level: 1, name: words("Create your account") })).toBeVisible();
    await expect(linkTo(page, `${SITE}/`)).toBeVisible();
    await signInByCode(page, "asha@example.com");
    await page.waitForURL((url) => url.origin === APP && url.pathname === "/");
    await expect(page.getByRole("main").getByRole("heading", { level: 1 })).toBeVisible();
  });

  test("Log in goes to the app's sign-in, as a returning person", async ({ page }) => {
    await page.goto("/");
    await linkTo(page, `${APP}/sign-in/`).click();
    await expect(page).toHaveURL(`${APP}/sign-in/`);
    await expect(page.getByRole("heading", { level: 1, name: words("Sign in") })).toBeVisible();
  });

  test("Start hosting goes to the host site, through its sign-in", async ({ page }) => {
    await homeIsServed(page);
    await page.goto("/earn/");
    await linkTo(page, `${HOST_URL}/`).first().click();
    await expect(page).toHaveURL(`${HOST_URL}/sign-in/`);
  });

  test("the app's sign-in links to the website's terms and privacy pages", async ({ page }) => {
    await page.goto(`${APP}/sign-in/`);
    await linkTo(page, `${SITE}/terms/`).click();
    await expect(page).toHaveURL(`${SITE}/terms/`);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(page.getByText(words(/^Version pilot-2026-12\./))).toBeVisible();
  });

  test("the old landing page redirects to the front door, and neither build serves the other's pages", async ({
    request,
  }) => {
    const moved = await request.get("/about/", { maxRedirects: 0 });
    expect(moved.status()).toBe(301);
    expect(moved.headers().location).toBe("/");
    const landing = await request.get("/about/");
    expect(landing.url()).toBe(`${SITE}/`);
    expect((await request.get("/sign-in/")).status()).toBe(404);
    expect((await request.get(`${APP}/pricing/`)).status()).toBe(404);
    expect((await request.get(`${APP}/about/`)).status()).toBe(404);
  });
});

test.describe("contact", () => {
  test("sends a message signed out, with how long the page was open, and names the grievance officer", async ({
    page,
  }, info) => {
    let sent: Record<string, unknown> | null = null;
    await fakeApi(page, {
      "/v1/public/contact": { json: support.contact() },
      "/v1/support/tickets": (call, request) => {
        sent = request.postDataJSON() as Record<string, unknown>;
        expect(request.headers()["authorization"]).toBeUndefined();
        return { json: support.newTicket(), status: 202 };
      },
    });
    await page.goto("/contact/");
    const officer = page.locator("[data-grievance]");
    await expect(officer.locator('[data-role="name"]')).toHaveText(support.contact().grievanceOfficer.name);
    // What the law asks us to promise, word for word.
    await expect(officer.locator('[data-role="days"]')).toHaveText(
      words("We acknowledge a grievance within 24 hours and resolve it within 15 days."),
    );
    await field(page, "contact-topic").selectOption("account");
    await field(page, "contact-message").fill("Please change my email address.");
    await field(page, "contact-reply").fill("asha@example.com");
    await page.clock.runFor(5000);
    await contactForm(page).locator('button[type="submit"]').click();
    await expect(contactForm(page).locator('[data-role="outcome"]')).toContainText("#1043");
    expect(sent).toMatchObject({ topic: "account", replyTo: "asha@example.com", website: "" });
    expect((sent as unknown as { elapsedMs: number }).elapsedMs).toBeGreaterThanOrEqual(3000);
    await expectAccessible(page);
    await capture(page, info, "public-contact-sent");
  });

  test("says plainly when the message isn't taken", async ({ page }) => {
    await fakeApi(page, {
      "/v1/public/contact": { json: support.contact() },
      "/v1/support/tickets": { status: 422, problem: "message-looks-automated" },
    });
    await page.goto("/contact/");
    await field(page, "contact-topic").selectOption("money");
    await field(page, "contact-message").fill("Hello");
    await field(page, "contact-reply").fill("asha@example.com");
    await contactForm(page).locator('button[type="submit"]').click();
    // The problem's own words.
    await expect(contactForm(page).locator('[data-role="outcome"]')).toContainText(
      words("That was sent faster than a person writes."),
    );
  });
});
