import { expect, test, type Page } from "@playwright/test";
import { token } from "./journey-support";
import { HOST_URL } from "./sites";
import { API, chooseUsername, expectAccessible, linkTo, region, signIn, watchConsole } from "./support";

/**
 * Access by invitation and the account, on the real stack (ADR 0024, scripts/e2e/agent-online.sh): a new person signs in,
 * agrees to the Terms and privacy notice with their age (ADR 0037), is asked for an invite code, a code that doesn't
 * work is refused, the one the script made lets them in, a code is used once, and Account saves a name and a choice
 * that are still there after a reload, shows the locked kinds locked, and signs out. The two new people are invented
 * @example.com users, signed in through the local sign-in server; the code comes from the script (E2E_INVITE_CODE),
 * made with the operator's create-invites. Found by test id, region and link address, never by the screen's words
 * (web/README.md "Browser tests").
 */
const base = process.env.E2E_WEB_USER ?? "";
const code = process.env.E2E_INVITE_CODE ?? "";

/** The kinds about money and safety, which are locked on by email and stay on in the app. */
const LOCKED = ["stopped-for-credit", "host-lost", "machine-offline"];

test.describe.configure({ mode: "serial" });

/** The name the journey gives its new person, typed with spaces around it that the server trims. */
const NAME = "Asha Rao";

const emailOf = (who: string): string => `${who}@example.com`;

/** Asks the sign-in screen for an email link to this address. */
async function emailLink(page: Page, who: string) {
  const form = page.getByTestId("email-form");
  await form.getByRole("textbox").fill(emailOf(who));
  await form.getByRole("button").click();
}

async function firstSignIn(page: Page, who: string) {
  await page.goto("/sign-in/");
  await emailLink(page, who);
  // The Terms and privacy notice first, with the age, before anything else; the server keeps the answer.
  await page.waitForURL("**/agree/**");
  await page.getByTestId("agree-terms").check();
  await page.getByTestId("agree-age").check();
  await page.getByTestId("agree").click();
  // Then the one name others see (ADR 0077): nothing else opens until it's chosen.
  await page.waitForURL("**/username/**");
  await chooseUsername(page, who);
  await page.waitForURL("**/invite/**");
  await expect(page.getByTestId("invite-code")).toBeVisible();
}

/** Uses a code, and gives the problem the server refused it with, or null when it took it. */
async function useCode(page: Page, typed: string): Promise<string | null> {
  await page.getByTestId("invite-code").fill(typed);
  const [answer] = await Promise.all([
    page.waitForResponse((response) => new URL(response.url()).pathname === "/v1/me/activate"),
    page.getByTestId("use-code").click(),
  ]);
  return answer.ok() ? null : ((await answer.json()) as { type: string }).type;
}

test("a new account enters its invite code, edits its account and signs out", async ({ page }) => {
  expect(base, "E2E_WEB_USER").not.toBe("");
  expect(code, "E2E_INVITE_CODE").toMatch(/^IDLE-[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  const finish = watchConsole(page);
  const who = `${base}-invite`;
  const address = emailOf(who);

  // First sign-in: the invite step, before anything else.
  await firstSignIn(page, who);
  await expectAccessible(page);
  // Nothing else is open to an account without a code, even by going straight to it.
  await page.goto("/book/");
  await page.waitForURL("**/invite/**");

  // A code that isn't one is refused, and said to be; the person types, and it's shown in groups.
  await page.getByTestId("invite-code").fill("idlezzzzzzzz");
  await expect(page.getByTestId("invite-code")).toHaveValue("IDLE-ZZZZ-ZZZZ");
  expect(await useCode(page, "idlezzzzzzzz")).toBe("/problems/invite-invalid");
  await expect(page.getByTestId("invite-code")).toHaveAttribute("aria-invalid", "true");

  // The real one, in lower case without dashes, lets them in: the welcome of a new account, then Home.
  expect(await useCode(page, code.replaceAll("-", "").toLowerCase())).toBeNull();
  await page.waitForURL("**/welcome/");
  await page.getByTestId("go-home").click();
  await page.waitForURL((url) => url.pathname === "/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();

  // Account, from the account's menu.
  await page.getByTestId("account-menu").filter({ visible: true }).click();
  await linkTo(page.getByRole("menu"), "/account/").click();
  await expect(region(page, "you-title")).toBeVisible();
  // The email is said once, among the ways to sign in, where the way signed in with now is marked.
  await linkTo(page.getByRole("main"), "/account/security/").click();
  const email = page.getByRole("main").getByText(address, { exact: true });
  await expect(email).toHaveCount(1);
  const emailWay = region(page, "ways-title").locator('[data-way="email"]');
  await expect(emailWay).toContainText(address);
  await expect(emailWay).toHaveAttribute("data-now", "true");
  await page.goBack();

  // Two switches a kind, email and the app; the locked kinds can't be turned off by email, and are on in the app.
  const choices = (await (
    await page.request.get(`${API}/v1/me/notifications`, {
      headers: { Authorization: `Bearer ${await token(page.request, who)}` },
    })
  ).json()) as { items: unknown[] };
  await expect(region(page, "notifications-title").getByRole("switch")).toHaveCount(choices.items.length * 2);
  for (const kind of LOCKED) {
    await expect(page.getByTestId(`${kind}-email`)).toBeDisabled();
    await expect(page.getByTestId(`${kind}-inApp`)).toBeChecked();
  }
  await expectAccessible(page);

  // A name, saved and still there after a reload.
  await page.getByTestId("edit-name").click();
  await page.getByTestId("name").fill(`  ${NAME} `);
  await page.getByTestId("save-name").click();
  await expect(page.getByTestId("edit-name")).toBeVisible();
  await expect(page.getByTestId("name-value")).toHaveText(NAME);

  // A choice, saved once the server has it, and still there after a reload.
  await page.getByTestId("low-credit-email").click();
  await expect(page.getByTestId("save-state")).toHaveAttribute("data-state", "saved");
  await expect(page.getByTestId("low-credit-email")).not.toBeChecked();
  await page.reload();
  await expect(page.getByTestId("name-value")).toHaveText(NAME);
  await expect(page.getByTestId("low-credit-email")).not.toBeChecked();
  await expect(page.getByTestId("low-credit-inApp")).toBeChecked();

  // Signing out, then in again: an active account goes straight to Home, with no code to enter.
  await page.getByTestId("sign-out").filter({ visible: true }).click();
  await page.waitForURL("**/sign-in/**");
  await emailLink(page, who);
  await page.waitForURL((url) => !url.pathname.startsWith("/sign-in"));
  expect(new URL(page.url()).pathname).not.toBe("/invite/");
  finish();
});

test("a code can be used once", async ({ page }) => {
  expect(code).not.toBe("");
  const finish = watchConsole(page);
  // The first test used the script's code; a second new person is told it isn't one that works.
  await firstSignIn(page, `${base}-invite-two`);
  expect(await useCode(page, code)).toBe("/problems/invite-invalid");
  await expect(page.getByTestId("invite-code")).toHaveAttribute("aria-invalid", "true");
  await expect(page).toHaveURL(/\/invite\//);
  finish();
});

/** The key the journey makes: what the test types, so the list and the sheet are found by it. */
const KEY = "Journey key";

test("a key is made, shown once, works, and is revoked", async ({ page, request }) => {
  const finish = watchConsole(page);
  // The person from the first test, whose invite code was used.
  await signIn(page, `${base}-invite`, "/account/keys/");
  await expect(region(page, "keys-title")).toBeVisible();
  await expectAccessible(page);

  const create = page.getByRole("form");
  await create.locator('[name="name"]').fill(KEY);
  await create.locator('button[type="submit"]').click();
  const shown = page.getByTestId("new-key");
  await expect(shown).toBeVisible();
  const key = (await shown.textContent()) ?? "";
  expect(key).toMatch(/^idleo_[a-z2-7]{52}$/);

  // The key acts as the person: it reads their account, and can't make another key.
  const asKey = { Authorization: `Bearer ${key}` };
  expect((await request.get(`${API}/v1/me`, { headers: asKey })).status()).toBe(200);
  const another = await request.post(`${API}/v1/api-keys`, {
    headers: { ...asKey, "Idempotency-Key": "journey-another" },
    data: { name: "another", scope: "full" },
  });
  expect(another.status()).toBe(403);
  expect(((await another.json()) as { type: string }).type).toBe("/problems/browser-sign-in-required");

  // Done: the key is gone from the page, and the list has it by its first characters.
  await page.getByTestId("done").click();
  await expect(shown).toHaveCount(0);
  const row = region(page, "keys-title").getByRole("listitem").filter({ hasText: KEY });
  await expect(row).toContainText(`${key.slice(0, 14)}…`);

  // Revoke, after being asked: the key stops working at once.
  await row.getByRole("button").click();
  await expect(page.getByRole("dialog")).toContainText(KEY);
  await page.getByRole("dialog").getByTestId("confirm").click();
  // The sheet closes once the server has revoked it; while it's open the list behind it is hidden from the reader, so
  // the row's absence alone would be read before the revoke is done.
  await expect(page.getByRole("dialog")).toBeHidden();
  await expect(row).toHaveCount(0);
  expect((await request.get(`${API}/v1/me`, { headers: asKey })).status()).toBe(401);
  finish();
});

/** The computer the command line says it runs on. */
const DEVICE = "journey-laptop";

test("a command line's sign-in is approved in the browser, and it gets its key", async ({
  page,
  request,
}) => {
  const finish = watchConsole(page);
  const started = await request.post(`${API}/v1/cli-logins`, { data: { deviceName: DEVICE } });
  expect(started.status()).toBe(201);
  const login = (await started.json()) as { id: string; userCode: string; pollToken: string };
  const poll = () =>
    request.post(`${API}/v1/cli-logins/${login.id}/token`, { data: { pollToken: login.pollToken } });
  expect((await poll()).status()).toBe(400);

  await signIn(page, `${base}-invite`, `/cli-login/?code=${login.userCode}`);
  await expect(page.getByTestId("device")).toContainText(DEVICE);
  await expect(page.getByTestId("code")).toHaveText(login.userCode);
  await expectAccessible(page);
  await page.getByTestId("approve").click();
  await expect(page.getByTestId("approved")).toBeVisible();

  // The waiting command line is handed a full key, named for the computer, once.
  const done = await poll();
  expect(done.status()).toBe(200);
  const key = (await done.json()) as { key: string; name: string; scope: string };
  expect(key).toMatchObject({ name: "CLI on journey-laptop", scope: "full" });
  expect((await poll()).status()).toBe(400);
  expect(
    (await request.get(`${API}/v1/me`, { headers: { Authorization: `Bearer ${key.key}` } })).status(),
  ).toBe(200);
  finish();
});

/**
 * One account, both sites (ADR 0058), on the real stack: the same person signs in on the renter app and on the host
 * site, each its own origin; both sides are open to them; their credit is the renter app's and their earnings the host
 * site's, never one shown as the other; and the menu on each leads to the other.
 */
test("one person rents and hosts with one account, signing in on each site", async ({ page, request }) => {
  expect(base, "E2E_WEB_USER").not.toBe("");
  const finish = watchConsole(page);
  await signIn(page, base, "/");
  await expect(page.getByRole("heading", { level: 1 })).toBeAttached();
  await expect(page.getByTestId("invite-code")).toHaveCount(0);
  await signIn(page, base, "/", HOST_URL);
  // The host site's own home, open to them: the checklist to start hosting, or the week's earnings once they host.
  await expect(region(page, "host-first-run-title").or(region(page, "week-title")).first()).toBeVisible();
  await expect(page.getByTestId("invite-code")).toHaveCount(0);

  const headers = { Authorization: `Bearer ${await token(request, base)}` };
  const me = (await (await request.get(`${API}/v1/me`, { headers })).json()) as { unlocked: string[] };
  expect(me.unlocked.sort()).toEqual(["hosting", "renting"]);
  // Credit is the renter's, earnings the host's: separate figures from separate calls (the ledger's two sides).
  const wallet = await request.get(`${API}/v1/wallet`, { headers });
  const earnings = await request.get(`${API}/v1/earnings`, { headers });
  expect(wallet.ok() && earnings.ok()).toBe(true);
  expect(Object.keys((await wallet.json()) as object)).toContain("availablePaise");
  expect(Object.keys((await earnings.json()) as object)).toContain("weekPaise");
  finish();
});

/**
 * The renter app's old hosting addresses (ADR 0058), on the real build: each a permanent redirect to the host site's,
 * query and all, so emails, bookmarks and older Windows apps keep working.
 */
test("the old hosting addresses redirect to the host site, query and all", async ({ request }) => {
  for (const [from, to] of [
    ["/hosting/", "/"],
    ["/hosting/machine/?id=01a1", "/laptop/?id=01a1"],
    ["/hosting/earnings/", "/earnings/"],
    ["/hosting/payout-details/", "/payout-details/"],
    ["/link/0199f0a2-7c1e-7d3a-9b2f-3c4d5e6f7a8b/", "/link/0199f0a2-7c1e-7d3a-9b2f-3c4d5e6f7a8b/"],
  ] as const) {
    const answer = await request.get(from, { maxRedirects: 0 });
    expect(answer.status(), from).toBe(301);
    expect(answer.headers().location, from).toBe(`${HOST_URL}${to}`);
  }
});
