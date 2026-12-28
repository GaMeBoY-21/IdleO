import { expect, test, type Locator, type Page, type Request } from "@playwright/test";
import * as data from "./fixtures";
import * as publicData from "./fixtures-public";
import { gpuApi, RTX_4060 } from "./fixtures-gpus";
import * as credit from "./fixtures-credit";
import * as hosting from "./fixtures-hosting";
import * as images from "./fixtures-images";
import * as privacy from "./fixtures-privacy";
import * as support from "./fixtures-support";
import * as trust from "./fixtures-trust";
import { hostingApi } from "./hosting-api";
import { HOST_URL } from "./sites";
import { fakeApi, linkTo, recordLayoutShifts, region, signIn, words, type Answer } from "./support";

/**
 * No screen moves while it loads (web/DESIGN.md "Motion": cumulative layout shift 0). Each screen is opened
 * afresh with the API slowed down, so its skeleton paints first and the data replaces it; the font swap counts
 * too. Measured in every screens project: phone and laptop, light and dark.
 */
/**
 * Waits until this browser has kept the signed-in account (src/api/persisted-cache.ts saves at most once a second), as
 * it has for anyone who comes back: the screen then paints from it. Without the wait, a screen opened within that second
 * painted its skeleton instead and moved when the account came.
 */
async function waitForKeptAccount(page: Page): Promise<void> {
  const kept = () =>
    page.evaluate(
      () =>
        new Promise<string>((resolve) => {
          // idb-keyval's own database and store, made the same way if this is the first to open it.
          const opened = indexedDB.open("keyval-store");
          opened.onupgradeneeded = () => opened.result.createObjectStore("keyval");
          opened.onerror = () => resolve("");
          opened.onsuccess = () => {
            const read = opened.result.transaction("keyval").objectStore("keyval").get("idleo.home-cache");
            read.onsuccess = () => {
              opened.result.close();
              resolve(typeof read.result === "string" ? read.result : "");
            };
            read.onerror = () => {
              opened.result.close();
              resolve("");
            };
          };
        }),
    );
  await expect.poll(kept, { timeout: 5_000 }).toContain('"kept-me"');
}

/** Each screen's `ready` is what arrives last, found by its place, id or state; by its words only where they're data. */
const screens: {
  name: string;
  path: string;
  site?: string;
  ready: (page: Page) => Locator;
  routes?: Record<string, Answer>;
}[] = [
  // The phone's "Run again" tile, and the laptop's "Run again" in the recent sessions: both come with the sessions.
  { name: "home", path: "/", ready: (page) => page.getByRole("main").locator('a[href*="from="]') },
  { name: "credit", path: "/credit/", ready: (page) => page.getByTestId("show-more") },
  {
    name: "a completed session",
    path: `/session/?id=${data.completed.id}`,
    ready: (page) => region(page, "outputs-title").locator("li a"),
  },
  {
    name: "a running session",
    path: `/session/?id=${data.running.id}`,
    ready: (page) => page.getByText(words(/^Last checkpoint saved/)),
  },
  {
    name: "a session starting on its GPU",
    path: `/session/?id=${data.finding.id}`,
    ready: (page) => page.getByTestId("cancel-request"),
  },
  { name: "all sessions", path: "/sessions/?show=ended", ready: (page) => page.getByTestId("show-more") },
  { name: "GPUs", path: "/browse/", ready: (page) => page.getByTestId("rent") },
  { name: "one GPU", path: `/browse/?id=${RTX_4060.id}`, ready: (page) => page.getByTestId("rent") },
  {
    name: "renting a GPU",
    path: `/start/?gpu=${RTX_4060.id}&service=fine-tune`,
    ready: (page) =>
      region(page, "preset-thoroughness").locator('button[value="standard"]').filter({ hasText: "≈ ₹5" }),
  },
  { name: "my files", path: "/files/", ready: (page) => page.getByText(words("my-llm-7b/")) },
  {
    name: "hosting",
    path: "/",
    site: HOST_URL,
    ready: (page) => linkTo(page, "/add/").filter({ visible: true }),
  },
  {
    name: "a running laptop",
    path: `/laptop/?id=${hosting.ROG.id}`,
    site: HOST_URL,
    ready: (page) => page.getByTestId("pause"),
  },
  {
    name: "a laptop's price",
    path: `/laptop/price/?id=${hosting.ROG.id}`,
    site: HOST_URL,
    ready: (page) => page.getByText(words(/One runs at a time, so your laptop stays usable/)),
  },
  {
    name: "what a laptop ran",
    path: `/sessions/?id=${hosting.ROG.id}`,
    site: HOST_URL,
    ready: (page) => page.getByRole("main").locator('tr[data-state="running"]'),
  },
  {
    name: "earnings",
    path: "/earnings/",
    site: HOST_URL,
    ready: (page) => region(page, "history-title").locator("tr[data-kind]"),
  },
  // The payouts' tiles arrive after the paint, each drawn first at its own height (ADR 0040).
  {
    name: "payouts",
    path: "/payouts/",
    site: HOST_URL,
    ready: (page) => region(page, "payout-history-title").locator('tr[data-state="failed"]'),
  },
  {
    name: "laptops",
    path: "/laptops/",
    site: HOST_URL,
    ready: (page) => page.getByText(words("Nikki's ROG Strix")),
  },
  { name: "host help", path: "/help/", site: HOST_URL, ready: (page) => region(page, "app-title") },
  {
    name: "payout details",
    path: "/payout-details/",
    site: HOST_URL,
    ready: (page) => page.getByTestId("upi-in-use"),
  },
  {
    name: "account",
    path: "/account/",
    ready: (page) => region(page, "notifications-title").getByRole("switch"),
  },
  {
    name: "API keys",
    path: "/account/keys/",
    ready: (page) => region(page, "keys-title").getByText(words("Dashboard")),
  },
  {
    name: "secrets",
    path: "/account/secrets/",
    ready: (page) => region(page, "secrets-title").locator("tbody").getByRole("row"),
    routes: { "/v1/secrets": { json: data.secrets() } },
  },
  {
    name: "reports",
    path: "/account/reports/",
    ready: (page) => region(page, "reports-title").getByRole("listitem"),
  },
  {
    // A check under way, a ready image with its warnings, a blocked one: each drawn at its own height from the first paint.
    name: "my images",
    path: "/account/images/",
    ready: (page) => page.locator('[data-state="checking"]'),
    routes: { "/v1/images": { json: images.imageList() } },
  },
  {
    // The rating and the report arriving as a rated session with a report: the block's height is the same as unrated.
    name: "a completed session already rated and reported",
    path: `/session/?id=${data.unreportedSession.id}`,
    ready: (page) => page.getByText(words("Report resolved, no refund")),
    routes: {
      [`/v1/sessions/${data.unreportedSession.id}`]: { json: data.unreportedSession },
      "/v1/sessions/[^/]+/rating": { json: trust.ratingGiven(data.unreportedSession) },
      "/v1/disputes": { json: trust.disputesPage([trust.disputeClosed]) },
    },
  },
  {
    name: "notifications",
    path: "/notifications/",
    ready: (page) => region(page, "notifications-title").getByRole("listitem"),
  },
  {
    name: "help",
    path: "/account/help/",
    ready: (page) => region(page, "sent-title").getByText(words("#1042")),
    routes: {
      "/v1/public/contact": { json: support.contact() },
      "/v1/support/tickets": { json: support.tickets() },
      "/v1/hosts": { json: { hosts: [] } },
    },
  },
  {
    name: "deleting the account",
    path: "/account/delete/",
    ready: (page) => page.getByRole("main").getByText(words(/You give up/)),
    routes: { "/v1/me/deletion": { json: privacy.deletionNone() } },
  },
  {
    name: "your data",
    path: "/account/data/",
    ready: (page) => page.getByTestId("export"),
    routes: {
      "/v1/me/data": { json: privacy.yourData() },
      "/v1/me/exports": { json: privacy.exportReady() },
    },
  },
  {
    name: "a CLI sign-in to approve",
    path: "/cli-login/?code=WDJB-MJHT",
    ready: (page) => page.getByTestId("device"),
  },
  {
    name: "adding a laptop",
    path: "/add/",
    site: HOST_URL,
    ready: (page) => page.getByTestId("coming-soon"),
  },
  {
    name: "linking a laptop",
    path: `/link/${hosting.LINK_ID}/`,
    site: HOST_URL,
    ready: (page) => page.getByTestId("earn"),
  },
];

test("sign-in loads without moving, its form arriving in the space kept for it", async ({ page }) => {
  // The email form's chunk held back, so its placeholder paints first and the form replaces it, as on a slow phone.
  await page.route(/\/assets\/EmailForm-[^/]+\.js$/, async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 600));
    await route.continue();
  });
  const shifts = await recordLayoutShifts(page);
  await page.goto("/sign-in/");
  await expect(page.getByTestId("email-form").locator('[name="email"]')).toBeVisible();
  await page.waitForTimeout(1000);
  const { total, sources } = await shifts();
  expect(total, `layout shifted by ${total}: ${sources.join(" | ")}`).toBe(0);
});

for (const screen of screens) {
  test(`${screen.name} loads without moving`, async ({ page }) => {
    await page.clock.setFixedTime(data.NOW);
    const routes = {
      ...hostingApi(),
      "/v1/me": { json: data.me() },
      "/v1/me/notifications": { json: data.notificationChoices() },
      "/v1/me/passkeys": { json: { passkeys: [] } },
      "/v1/api-keys": { json: data.apiKeys() },
      "/v1/notifications": { json: data.inbox() },
      "/v1/cli-logins": { json: data.pendingCliLogin() },
      "/v1/templates": { json: data.templates },
      "/v1/wallet": { json: data.asha.wallet },
      "/v1/availability": { json: data.availability },
      // The renter's home asks these once it has painted (ADR 0058).
      "/v1/usage": { json: data.usageOf(data.asha.sessions) },
      "/v1/public/availability": { json: publicData.availability() },
      "/v1/sessions": {
        json: data.sessionsPage(data.asha.sessions, {
          active: screen.path.includes("ended") ? false : undefined,
        }),
      },
      "/v1/sessions/[^/]+/events": "hold" as const,
      "/v1/sessions/[^/]+/logs": {
        json: { chunks: data.logChunks(data.running), nextCursor: null, complete: true },
      },
      "/v1/sessions/[^/]+/outputs": { json: data.outputs },
      // A session that ran has its conversation, whose row is kept while it's asked for (ADR 0078).
      "/v1/messages/sessions/[^/]+": { json: data.sessionThread() },
      "/v1/sessions/[^/]+/rating": { json: trust.ratingOpen(data.completed) },
      // A session's report arrives with its status in a row of the same height as "Report a problem".
      "/v1/disputes": { json: trust.disputesPage() },
      [`/v1/sessions/${data.running.id}`]: { json: data.running },
      [`/v1/sessions/${data.finding.id}`]: { json: data.finding },
      "/v1/uploads/[^/]+": { json: data.sessionUpload },
      "/v1/uploads": { json: data.uploadsPage() },
      "/v1/session-quotes": (_call: number, request: Request) =>
        data.quoteAnswer(request.postDataJSON() as { maxSpendPaise: number; vramNeededMb?: number }),
      "/v1/sessions/[^/]+": { json: data.completed },
      ...gpuApi(),
      "/v1/wallet/transactions": { json: data.history(0) },
      // The Credit page's money in (ADR 0039), each arriving after the paint like the rest.
      "/v1/wallet/billing-details": { json: credit.billingDetails },
      "/v1/wallet/invoices": { json: credit.invoices },
      "/v1/wallet/refund-requests": { json: credit.noRefunds },
    };
    // The screen's own answers first: the first route that matches a path wins.
    const answers: Record<string, Answer> = { ...screen.routes };
    for (const [path, answer] of Object.entries(routes)) {
      answers[path] ??= answer;
    }
    await fakeApi(page, answers);
    // The host site's screens on its own address, signed in there (ADR 0058).
    const site = screen.site ?? "";
    await signIn(page, "asha", "/", site);
    await waitForKeptAccount(page);
    // Over the quick answers, never in place of them: the home page still asks for things, and in a gap between the two it
    // would ask the real server, which doesn't know this person.
    await fakeApi(page, answers, { delayMs: 600 });
    const shifts = await recordLayoutShifts(page);
    await page.goto(`${site}${screen.path}`);
    await expect(screen.ready(page).first()).toBeVisible({ timeout: 10_000 });
    await page.waitForTimeout(1000);
    const { total, sources } = await shifts();
    expect(total, `layout shifted by ${total}: ${sources.join(" | ")}`).toBe(0);
  });
}
