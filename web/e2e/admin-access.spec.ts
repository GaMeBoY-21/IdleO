import { createHmac } from "node:crypto";
import { expect, test, type CDPSession, type Page } from "@playwright/test";
import { token } from "./journey-support";
import { adminTable, API, linkTo, signIn, words } from "./support";
import { ADMIN_URL, APP_URL, HOST_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * Who sees what in the console, against the real stack (ADR 0051), run with the admin journey by
 * scripts/e2e/agent-online.sh: an Owner, a Support admin and an Auditor each go through their screens and find only what
 * they may. The Owner then adds a passkey on a virtual authenticator and signs in with it.
 */
const owner = process.env.E2E_PASSKEY_ADMIN;
const support = process.env.E2E_SUPPORT_ADMIN;
const auditor = process.env.E2E_AUDITOR_ADMIN;

function codeNow(secret: string, ahead = 0): string {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const char of secret) {
    bits += alphabet.indexOf(char).toString(2).padStart(5, "0");
  }
  const key = Buffer.from(bits.match(/.{8}/g)!.map((byte) => Number.parseInt(byte, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 1000 / 30) + ahead));
  const hash = createHmac("sha1", key).update(counter).digest();
  const offset = hash[19]! & 0x0f;
  return ((hash.readUInt32BE(offset) & 0x7fffffff) % 1_000_000).toString().padStart(6, "0");
}

async function enrol(page: Page): Promise<string> {
  await expect(page.locator('main[data-step="enrol"]')).toBeVisible();
  const secret = (await page.getByTestId("secret").textContent())!.trim();
  await page.locator('[name="totp"]').fill(codeNow(secret));
  await page.getByTestId("check-the-code").click();
  await page.getByTestId("saved").click();
  return secret;
}

/** The console's sidebar. */
const nav = (page: Page) => page.getByTestId("admin-nav");

/** The addresses of the console's sections, once they're drawn. */
async function sections(page: Page): Promise<string[]> {
  await expect(nav(page).getByRole("link").first()).toBeVisible();
  return nav(page)
    .getByRole("link")
    .evaluateAll((links) => links.map((link) => link.getAttribute("href") ?? ""));
}

/** Signs in again with a code, as a reload asks (the admin session is held in memory only). */
async function codeAgain(page: Page, secret: string): Promise<void> {
  await expect(page.locator('main[data-step="sign-in"]')).toBeVisible();
  await page.locator('[name="totp"]').fill(codeNow(secret, 1));
  await page.getByTestId("sign-in").click();
}

test.describe("each admin sees only what they may", () => {
  test.skip(!owner || !support || !auditor, "run by scripts/e2e/agent-online.sh");

  test("Support has their sections, and an action they can't take says why", async ({ page }) => {
    await signIn(page, support!, "/admin/");
    const secret = await enrol(page);
    await expect(nav(page)).toBeVisible();
    const shown = await sections(page);
    expect(shown).toContain("/admin/users/");
    expect(shown).toContain("/admin/tickets/");
    expect(shown).toContain("/admin/security/");
    expect(shown).not.toContain("/admin/audit/");
    expect(shown).not.toContain("/admin/money/");
    expect(shown).not.toContain("/admin/payouts/");

    // An address typed by hand says which permission is missing, and asks the server for nothing.
    await page.goto("/admin/audit/");
    await codeAgain(page, secret);
    await expect(page.getByTestId("needs-permission")).toHaveAttribute("data-permission", "audit.read");
  });

  test("the Auditor reads the audit log and can change nothing", async ({ page }) => {
    await signIn(page, auditor!, "/admin/");
    await enrol(page);
    await expect(nav(page)).toBeVisible();
    const shown = await sections(page);
    expect(shown).toContain("/admin/audit/");
    expect(shown).toContain("/admin/money/");
    await linkTo(nav(page), "/admin/audit/").click();
    await expect(adminTable(page, "audit")).toBeVisible();
    await linkTo(nav(page), "/admin/users/").click();
    await adminTable(page, "users").locator('a[href^="/admin/users/?"][href*="id="]').first().click();
    const suspend = page.getByTestId("suspend").or(page.getByTestId("reinstate")).first();
    await expect(suspend).toBeDisabled();
    await expect(suspend).toHaveAccessibleDescription(words(/permission/));
  });

  test("the Owner sees everything, makes a passkey on a virtual authenticator, and signs in with it", async ({
    page,
    context,
  }) => {
    test.setTimeout(180_000);
    const client: CDPSession = await context.newCDPSession(page);
    await client.send("WebAuthn.enable");
    await client.send("WebAuthn.addVirtualAuthenticator", {
      options: {
        protocol: "ctap2",
        transport: "internal",
        hasResidentKey: true,
        hasUserVerification: true,
        isUserVerified: true,
      },
    });

    await signIn(page, owner!, "/admin/");
    await enrol(page);
    await expect(nav(page)).toBeVisible();
    expect((await sections(page)).length).toBeGreaterThan(20);

    await linkTo(nav(page), "/admin/security/").click();
    await page.locator('[name="passkey-name"]').fill("Virtual key");
    await page.getByTestId("add-a-passkey").click();
    await expect(adminTable(page, "passkeys")).toContainText(words("Virtual key"));

    await page.reload();
    await expect(page.getByTestId("use-my-passkey")).toBeVisible();
    await page.getByTestId("use-my-passkey").click();
    await expect(nav(page)).toBeVisible();

    // The code stays as the fallback.
    await page.reload();
    await page.getByTestId("use-a-code").click();
    await expect(page.locator('[name="totp"]')).toBeVisible();
  });
});

test.describe("finding anything", () => {
  const finder = process.env.E2E_FIND_ADMIN;
  const person = process.env.E2E_WEB_USER;
  test.skip(!finder || !person, "run by scripts/e2e/agent-online.sh");

  test("Ctrl-K finds a person by their whole email, whose page has a timeline, a note, a tag and linked accounts", async ({
    page,
  }) => {
    test.setTimeout(180_000);
    await signIn(page, finder!, "/admin/");
    const secret = await enrol(page);
    await expect(nav(page)).toBeVisible();

    await page.keyboard.press("Control+k");
    await page.getByRole("dialog").getByRole("combobox").fill(`${person}@example.com`);
    const found = page.locator('[data-group="user"]').getByRole("option").first();
    await expect(found).toBeVisible();
    // Masked in the results as everywhere else.
    await expect(found).not.toContainText(words(`${person}@example.com`));
    await page.keyboard.press("Enter");
    await expect(page).toHaveURL(/\/admin\/users\/\?id=/);

    // The one timeline, by kind.
    const timeline = page.getByTestId("record-timeline");
    await expect(timeline).toBeVisible();
    await page.getByTestId("timeline-kinds").locator('button[value="security"]').click();
    await expect(timeline.getByText(words("sign in")).first()).toBeVisible();

    // A note, pinned, shows at the top; a tag goes on and stays.
    await page.locator('[data-tab="notes"]').click();
    await page.locator('[name="note"]').fill("Called about a **refund**");
    await page.locator('[name="pinned"]').check();
    await page.getByTestId("add-the-note").click();
    await expect(page.getByTestId("notes").getByText(words("refund"))).toBeVisible();
    await expect(
      page.getByRole("alert").or(page.getByRole("status")).getByText(words("refund")).first(),
    ).toBeVisible();
    await page.locator('[name="add-tag"]').selectOption("vip");
    await expect(page.getByTestId("remove-tag-vip")).toBeVisible();

    // Trust & Safety's lead: this browser and address signed in as both of them.
    await page.locator('[data-tab="linked"]').click();
    await expect(page.getByTestId("linked-accounts").getByText(words("same browser")).first()).toBeVisible();

    // The address says which tab: it can be linked.
    await expect(page).toHaveURL(/tab=linked/);

    // Any list's view is in its address: an order, a column left out, and a file of it, asked for with a recent factor.
    await page.goto("/admin/invites/?sort=createdAt:asc&hide=Lapses");
    const signingIn = page.locator('main[data-step="sign-in"]');
    const invites = adminTable(page, "invites");
    await expect(signingIn.or(invites)).toBeVisible();
    if (await signingIn.isVisible()) {
      await codeAgain(page, secret);
    }
    await expect(invites).toBeVisible();
    // The column left out by the address, by the name the address gives it.
    await expect(invites.locator('th[data-column="Lapses"]')).toHaveCount(0);
    await page.getByTestId("export-csv").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("counting the invites");
    const file = page.waitForEvent("download");
    await sheet.getByTestId("confirm").click();
    // A session this new has its factor; after 5 minutes the step-up dialog asks first.
    expect((await file).suggestedFilename()).toBe("invites.csv");
  });
});

/**
 * The console is the admin site's alone (ADR 0058): the renter app sends its old console addresses there, query and all;
 * the admin site's own root leads to the console; and the console's API answers the admin site's origin, never the
 * renter app's or the host site's, whatever the caller's sign-in.
 */
test("the console is only on the admin site", async ({ request }) => {
  test.skip(!owner, "needs scripts/e2e/agent-online.sh");
  const moved = await request.get(`${APP_URL}/admin/users/?id=42`, { maxRedirects: 0 });
  expect(moved.status()).toBe(301);
  expect(moved.headers()["location"]).toBe(`${ADMIN_URL}/admin/users/?id=42`);
  const home = await request.get(`${APP_URL}/admin/`, { maxRedirects: 0 });
  expect([home.status(), home.headers()["location"]]).toEqual([301, `${ADMIN_URL}/admin/`]);
  const root = await request.get(`${ADMIN_URL}/`, { maxRedirects: 0 });
  expect([root.status(), root.headers()["location"]]).toEqual([301, "/admin/"]);

  const bearer = `Bearer ${await token(request, owner)}`;
  for (const elsewhere of [APP_URL, HOST_URL]) {
    const refused = await request.get(`${API}/admin/v1/session`, {
      headers: { Authorization: bearer, Origin: elsewhere },
    });
    expect(refused.ok(), elsewhere).toBe(false);
    expect(refused.headers()["access-control-allow-origin"], elsewhere).toBeUndefined();
  }
  const answered = await request.get(`${API}/admin/v1/session`, {
    headers: { Authorization: bearer, Origin: ADMIN_URL },
  });
  expect(answered.status()).toBe(200);
  expect(answered.headers()["access-control-allow-origin"]).toBe(ADMIN_URL);
});
