import { createHmac } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { expect, test, type Browser, type Page } from "@playwright/test";
import { adminTable, API, linkTo, signIn, typeToConfirm, words } from "./support";
import { ADMIN_URL, APP_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * A realistic day for each role, against the real stack (ADR 0057), run by scripts/e2e/agent-online.sh in four parts, each
 * on a stack of its own (`--grep` picks them): Support and the Auditor; Trust & Safety, then six months on; Operations;
 * and, once money has moved, Finance's reconciliation, batch and CA pack at the start of next month and the Owner's
 * close of the month the money moved in. Within a part they run in order, as they share its world and its clock.
 */
const owner = process.env.E2E_ROLE_OWNER;
const approver = process.env.E2E_ROLE_APPROVER;
const operations = process.env.E2E_ROLE_OPERATIONS;
const support = process.env.E2E_ROLE_SUPPORT;
const trust = process.env.E2E_ROLE_TRUST;
const finance = process.env.E2E_ROLE_FINANCE;
const auditor = process.env.E2E_ROLE_AUDITOR;
const person = process.env.E2E_ROLE_PERSON ?? "";
const personId = process.env.E2E_ROLE_PERSON_ID ?? "";
const personToken = process.env.E2E_ROLE_PERSON_TOKEN ?? "";
const other = process.env.E2E_ROLE_OTHER ?? "";
const ticket = process.env.E2E_ROLE_TICKET ?? "";
const lateTicket = process.env.E2E_ROLE_LATE_TICKET ?? "";
const macro = process.env.E2E_ROLE_MACRO ?? "";
const month = process.env.E2E_ROLE_MONTH ?? "";
const release = process.env.E2E_ROLE_RELEASE ?? "";
const clockFile = process.env.E2E_CLOCK_FILE ?? "";
/** Where each admin's authenticator secret is kept for the rest of a run (gitignored private/e2e/, a test stack's). */
const secrets = process.env.E2E_ROLE_SECRETS ?? "";

test.skip(!owner, "run by scripts/e2e/agent-online.sh");
test.describe.configure({ mode: "serial" });

function offset(): number {
  try {
    return Number(readFileSync(clockFile, "utf8").trim()) || 0;
  } catch {
    return 0;
  }
}

/** Moves the whole stack's clock on to this time, and waits until the control plane has read it. */
async function clockTo(page: Page, when: Date): Promise<void> {
  writeFileSync(clockFile, String(Math.floor((when.getTime() - Date.now()) / 1000)));
  await page.waitForTimeout(1_000);
}

/** RFC 6238 on the stack's clock: the authenticator's code for this secret now. */
function codeNow(secret: string): string {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const char of secret) {
    bits += alphabet.indexOf(char).toString(2).padStart(5, "0");
  }
  const key = Buffer.from(bits.match(/.{8}/g)!.map((byte) => Number.parseInt(byte, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor((Date.now() / 1000 + offset()) / 30)));
  const hash = createHmac("sha1", key).update(counter).digest();
  const at = hash[19]! & 0x0f;
  return ((hash.readUInt32BE(at) & 0x7fffffff) % 1_000_000).toString().padStart(6, "0");
}

/** A code from a fresh 30-second step: one is accepted once per step, and one typed at a step's end may land in the next. */
async function freshCode(page: Page, secret: string): Promise<string> {
  const into = (Date.now() / 1000 + offset()) % 30;
  if (into > 22) {
    await page.waitForTimeout((30 - into + 0.5) * 1000);
  }
  return codeNow(secret);
}

/** An admin's own browser, and where the clock stood when they last signed in. */
type Admin = { page: Page; secret: string; signedInAt: number };
const admins = new Map<string, Admin>();

/** This admin's own browser: enrolled at their first visit, signed in again if their session has run out. */
async function as(browser: Browser, user: string): Promise<Admin> {
  const known = admins.get(user);
  if (known) {
    return known;
  }
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  await signIn(page, user, "/admin/");
  const enrolling = page.locator('main[data-step="enrol"]');
  const signingIn = page.locator('main[data-step="sign-in"]');
  await expect(enrolling.or(signingIn)).toBeVisible();
  let secret: string;
  if (await enrolling.isVisible()) {
    secret = (await page.getByTestId("secret").textContent())!.trim();
    await page.locator('[name="totp"]').fill(await freshCode(page, secret));
    await page.getByTestId("check-the-code").click();
    await expect(page.getByTestId("recovery-codes").getByRole("listitem")).toHaveCount(10);
    await page.getByTestId("saved").click();
    writeFileSync(`${secrets}/${user}`, secret);
  } else {
    // Enrolled by an earlier part of the same run, on the same stack: their authenticator is the file it kept.
    secret = readFileSync(`${secrets}/${user}`, "utf8").trim();
    await page.waitForTimeout(31_000);
    await page.locator('[name="totp"]').fill(await freshCode(page, secret));
    await page.getByTestId("sign-in").click();
  }
  await expect(page.getByTestId("admin-nav")).toBeVisible();
  // Whenever the console asks for a recent factor, they give one, and what they were doing goes on by itself: the
  // step-up is the one dialog with a code in it.
  const asked = page.getByRole("dialog").filter({ has: page.locator('[name="totp"]') });
  await page.addLocatorHandler(asked, async () => {
    await page.waitForTimeout(31_000);
    await asked.locator('[name="totp"]').fill(await freshCode(page, secret));
    await asked.locator('button[type="submit"]').click();
    await expect(asked).toBeHidden({ timeout: 30_000 });
  });
  const admin = { page, secret, signedInAt: offset() };
  admins.set(user, admin);
  return admin;
}

/**
 * Signs in the second admin before anything is asked of them: only an admin whose second factor is confirmed counts as
 * one who can approve, and a request made while nobody else can goes solo, to wait out its cooling instead.
 */
async function approverReady(browser: Browser): Promise<void> {
  await as(browser, approver!);
}

/** Their session has run out with the clock: the page loads again and asks them for a code, as it does a person. */
async function again(admin: Admin): Promise<void> {
  const { page, secret } = admin;
  await page.goto("/admin/");
  await expect(page.locator('main[data-step="sign-in"]')).toBeVisible();
  await page.waitForTimeout(31_000);
  await page.locator('[name="totp"]').fill(await freshCode(page, secret));
  await page.getByTestId("sign-in").click();
  await expect(page.getByTestId("admin-nav")).toBeVisible();
  admin.signedInAt = offset();
}

/** To a section from the sidebar, by its address, and its page drawn. */
async function go(page: Page, href: string): Promise<void> {
  await linkTo(page.getByTestId("admin-nav"), href).click();
  await expect(page).toHaveURL((url) => url.pathname === href);
  await expect(page.getByRole("main").getByRole("heading", { level: 1 })).toBeVisible();
}

/** The open action sheet, with `reason`, and what must be typed if it asks: then its confirm button. */
async function confirm(page: Page, reason: string): Promise<void> {
  const sheet = page.getByRole("dialog").filter({ has: page.getByTestId("confirm") });
  await sheet.locator('[name="reason"]').fill(reason);
  if ((await sheet.getByTestId("typed").count()) > 0) {
    await typeToConfirm(sheet);
  }
  await sheet.getByTestId("confirm").click();
  // What goes to another admin stays open to say so, until it's dismissed.
  const done = page.getByRole("dialog").getByTestId("done");
  await expect(sheet.or(done).first())
    .toBeHidden({ timeout: 5_000 })
    .catch(async () => {
      if (await done.isVisible()) {
        await done.click();
      }
    });
  await expect(page.getByRole("dialog")).toHaveCount(0, { timeout: 60_000 });
}

/** A second admin approves what must not rest on one person, from their own screen: the request asked for with `reason`. */
async function approved(browser: Browser, reason: string): Promise<void> {
  const admin = await as(browser, approver!);
  // A jump of the clock has ended the session they had.
  if (admin.signedInAt !== offset()) {
    await again(admin);
  }
  const { page } = admin;
  // From another screen, so the list is read afresh: a second request finds them on Approvals already.
  await go(page, "/admin/");
  await go(page, "/admin/approvals/");
  const request = adminTable(page, "approvals")
    .getByRole("row")
    .filter({ hasText: words(reason) })
    .first();
  await expect(request).toBeVisible();
  await request.getByTestId("approve").click();
  await confirm(page, "I checked this with the person who asked");
}

/** Their person's page, found by the search box (by email, a whole id or a whole @username): its one result's record. */
async function openPerson(page: Page, email: string): Promise<void> {
  await go(page, "/admin/users/");
  const search = page.getByRole("search");
  await search.getByRole("textbox").fill(email);
  await search.locator('button[type="submit"]').click();
  const found = adminTable(page, "users").locator('a[href^="/admin/users/?"][href*="id="]');
  await expect(found).toHaveCount(1, { timeout: 15_000 });
  await found.click();
}

test("Support: the inbox, a macro, a target run out, and a reveal with a reason", async ({ browser }) => {
  test.setTimeout(480_000);
  const admin = await as(browser, support!);
  const { page } = admin;
  await page.keyboard.press("g");
  await page.keyboard.press("i");
  await expect(page).toHaveURL((url) => url.pathname === "/admin/inbox/");
  const inbox = (title: string) =>
    adminTable(page, "inbox")
      .getByRole("row")
      .filter({ hasText: words(title) });
  await page.locator('[name="type"]').selectOption("ticket");
  const row = inbox(ticket);
  await expect(row).toBeVisible({ timeout: 30_000 });
  await row.getByTestId("claim").click();
  // Claimed: theirs to let go of now.
  await expect(row.getByTestId("let-go")).toBeVisible();
  await row.getByTestId("macro").click();
  await page.getByRole("dialog").locator('[name="macro"]').selectOption({ label: macro });
  await confirm(page, "It's the answer they need");
  await expect(inbox(ticket)).toHaveCount(0, { timeout: 30_000 });

  // A reveal: nothing without a reason, and then the whole address, logged.
  await openPerson(page, `${person}@example.com`);
  await page.getByTestId("reveal").first().click();
  await confirm(page, "They asked us to confirm the address on file");
  await expect(page.getByText(words(`${person}@example.com`)).first()).toBeVisible({ timeout: 60_000 });

  // The clock moves on three days: the ticket nobody answered is past its target, which the inbox says in words.
  await clockTo(page, new Date(Date.now() + offset() * 1000 + 3 * 86_400_000));
  await again(admin);
  await go(page, "/admin/inbox/");
  await page.locator('[name="type"]').selectOption("ticket");
  await expect(inbox(lateTicket)).toContainText(words("Past its target"), { timeout: 30_000 });
});

test("Trust & Safety: linked accounts, the ladder, and an appeal another admin decides", async ({
  browser,
}) => {
  test.setTimeout(480_000);
  await approverReady(browser);
  // Two people on one browser and address, one after the other: what links them.
  for (const who of [person, other]) {
    const context = await browser.newContext();
    await signIn(await context.newPage(), who, "/", APP_URL);
    await context.close();
  }

  const { page } = await as(browser, trust!);
  await openPerson(page, personId);
  await page.locator('[data-tab="linked"]').click();
  await expect(page.getByTestId("linked-accounts").getByText(words("same browser")).first()).toBeVisible({
    timeout: 30_000,
  });

  await page.locator('[data-tab="enforcement"]').click();
  // Nobody has taken a step yet: the panel says so, and counts nothing.
  await expect(page.getByTestId("empty")).toBeVisible();
  await page.getByTestId("take-a-step").click();
  await page.getByRole("dialog").locator('[name="step"]').selectOption("warn");
  await confirm(page, "A first warning about how they use the service");
  await expect(page.getByTestId("strikes")).toHaveAttribute("data-renter", "1", { timeout: 30_000 });

  // They appeal, from their side.
  const headers = { Authorization: `Bearer ${personToken}`, "Content-Type": "application/json" };
  const theirs = (await (await page.request.get(`${API}/v1/me/enforcements`, { headers })).json()) as {
    enforcements: { id: string }[];
  };
  const appealed = await page.request.post(`${API}/v1/me/enforcements/${theirs.enforcements[0]!.id}/appeal`, {
    headers: { ...headers, "Idempotency-Key": `"${crypto.randomUUID()}"` },
    data: { body: "I think this was a misunderstanding of what I was running." },
  });
  expect(appealed.ok(), await appealed.text()).toBe(true);

  // Who enforced it can't decide it while another admin can.
  /** Their appeal, opened from the list. */
  const openAppeal = async (on: Page) => {
    await go(on, "/admin/appeals/");
    await adminTable(on, "appeals")
      .getByRole("row")
      .filter({ hasText: words(personId.slice(-8)) })
      .first()
      .locator('a[href^="/admin/appeals/?"][href*="id="]')
      .first()
      .click();
  };
  await openAppeal(page);
  await page.getByTestId("keep-the-decision").click();
  const sheet = page.getByRole("dialog");
  await sheet.locator('[name="reason"]').fill("I read it again and it stands");
  await sheet.getByTestId("confirm").click();
  // Refused, and the sheet says why.
  await expect(sheet.getByRole("alert").first()).toBeVisible({ timeout: 60_000 });
  await sheet.getByTestId("keep").click();

  const second = await as(browser, approver!);
  await openAppeal(second.page);
  await second.page.getByTestId("keep-the-decision").click();
  const decide = second.page.getByRole("dialog");
  await decide.locator('[name="reason"]').fill("I read what they said and the warning stands");
  await decide.getByTestId("confirm").click();
  await expect(decide).toBeHidden({ timeout: 60_000 });
  await expect(second.page.getByTestId("decided")).toBeVisible({ timeout: 30_000 });
});

test("Operations: a rollout, widened with approval and paused, and maintenance mode", async ({ browser }) => {
  test.setTimeout(480_000);
  await approverReady(browser);
  const { page } = await as(browser, operations!);
  await go(page, "/admin/fleet/");
  const rollout = adminTable(page, "rollouts")
    .getByRole("row")
    .filter({ hasText: words(release) });
  await expect(rollout).toBeVisible();
  // Its state: a share like "5%", or "paused".
  const share = rollout.getByRole("cell").nth(1);
  const before = await share.innerText();
  await rollout.getByTestId("widen").click();
  await confirm(page, "The first hosts look healthy, so a wider share");
  await approved(browser, "The first hosts look healthy, so a wider share");
  // Once the approval has run, the screen read again, from another: the widened rollout, at its new version.
  await expect(async () => {
    await go(page, "/admin/");
    await go(page, "/admin/fleet/");
    await expect(share).not.toHaveText(before, { timeout: 2_000 });
  }).toPass({ timeout: 60_000 });
  await rollout.getByTestId("pause").click();
  await confirm(page, "Holding it here over the weekend");

  await go(page, "/admin/flags/");
  const flag = adminTable(page, "flags")
    .getByRole("row")
    .filter({ hasText: words("maintenance") });
  await flag.getByTestId("pause").click();
  await confirm(page, "Planned database work");
  const status = (await (await page.request.get(`${API}/v1/public/status`)).json()) as {
    maintenance: boolean;
  };
  expect(status.maintenance).toBe(true);
  await flag.getByTestId("resume").click();
  await confirm(page, "The work is finished");
  await approved(browser, "The work is finished");
  await expect
    .poll(
      async () =>
        ((await (await page.request.get(`${API}/v1/public/status`)).json()) as { maintenance: boolean })
          .maintenance,
      {
        timeout: 60_000,
      },
    )
    .toBe(false);
});

test("Auditor: reads everything they may, changes nothing, and the audit chain holds", async ({
  browser,
}) => {
  test.setTimeout(480_000);
  const { page } = await as(browser, auditor!);
  for (const href of [
    "/admin/users/",
    "/admin/sessions/",
    "/admin/ledger/",
    "/admin/months/",
    "/admin/audit/",
  ]) {
    await go(page, href);
  }
  await page.getByTestId("check-the-chain").click();
  await expect(page.getByTestId("chain-intact")).toBeVisible({ timeout: 60_000 });
  // Actions they can't take say why, instead of failing.
  await openPerson(page, personId);
  await expect(page.getByTestId("grant-credit")).toBeDisabled();
  await go(page, "/admin/inbox/").catch(() => undefined);
});

test("Finance, at the start of next month: reconciliation, a payout batch and the CA pack", async ({
  browser,
}) => {
  test.setTimeout(600_000);
  await approverReady(browser);
  const admin = await as(browser, finance!);
  const { page } = admin;
  const [year, monthNumber] = month.split("-").map(Number) as [number, number];
  // Nine days into next month, in India, at noon: a Monday has come since the hosts said where to pay them.
  await clockTo(page, new Date(Date.UTC(year, monthNumber, 9, 6, 30)));
  await again(admin);

  await go(page, "/admin/money/");
  await page.getByTestId("run-the-check-now").click();
  await confirm(page, "The month's first reconciliation");
  await expect(adminTable(page, "wallet-reconciliation").getByRole("row").nth(1)).toBeVisible({
    timeout: 60_000,
  });

  await go(page, "/admin/payouts/");
  // The week's own batch: a Monday has passed, so the server makes it within a minute, and the month waits for its release.
  const week = adminTable(page, "payout-runs")
    .getByRole("row")
    .filter({ hasText: words("weekly") })
    .locator('a[data-state="preview"]');
  // From another screen, so the list is read afresh: loading the page again would end their session.
  await expect(async () => {
    await go(page, "/admin/");
    await go(page, "/admin/payouts/");
    await expect(week.first()).toBeVisible({ timeout: 5_000 });
  }).toPass({ timeout: 120_000 });
  await week.first().click();
  await page.getByTestId("release").click();
  await confirm(page, "I checked the preview against the ledger");
  await approved(browser, "I checked the preview against the ledger");

  await go(page, "/admin/tax/");
  await page.locator('[name="month"]').fill(month);
  await page.getByTestId("ask-for-ca-pack").click();
  await confirm(page, `The CA's files for ${month}`);
  await approved(browser, `The CA's files for ${month}`);
  await go(page, "/admin/approvals/");
  // What they asked for, once approved, is among their own requests.
  await page.locator('[name="show"]').selectOption("mine");
  const download = page.waitForEvent("download", { timeout: 60_000 });
  await page.getByTestId("fetch-the-file").first().click();
  expect((await download).suggestedFilename()).toContain(month);
});

test("Owner: an approval, a kill switch, and closing the month the money moved in", async ({ browser }) => {
  test.setTimeout(600_000);
  await approverReady(browser);
  const admin = await as(browser, owner!);
  const { page } = admin;
  await page.keyboard.press("g");
  await page.keyboard.press("c");
  await expect(page).toHaveURL((url) => url.pathname === "/admin/");
  await expect(page.getByTestId("at-a-glance")).toBeVisible();

  // A kill switch: pausing is immediate, running again is another admin's to approve.
  await go(page, "/admin/flags/");
  const flag = adminTable(page, "flags")
    .getByRole("row")
    .filter({ hasText: words("signups") });
  await flag.getByTestId("pause").click();
  await confirm(page, "We're seeing a wave of bad sign-ups");
  await flag.getByTestId("resume").click();
  await confirm(page, "It has passed");
  await approved(browser, "It has passed");
  await expect(flag.getByTestId("pause")).toBeVisible({ timeout: 60_000 });

  // The month, once its checklist holds.
  await go(page, "/admin/money/");
  await page.getByTestId("run-the-check-now").click();
  await confirm(page, "The last check before closing");
  await go(page, "/admin/months/");
  const row = adminTable(page, "months")
    .getByRole("row")
    .filter({ hasText: words(month) });
  await expect(row.getByTestId("close-month"), await row.innerText()).toBeVisible({
    timeout: 60_000,
  });
  await row.getByTestId("close-month").click();
  await confirm(page, `Everything for ${month} is reconciled`);
  await approved(browser, `Everything for ${month} is reconciled`);
  // Once the approval has run: the screen read again, from another, as a person coming back to it.
  await expect(async () => {
    await go(page, "/admin/");
    await go(page, "/admin/months/");
    await expect(row.getByTestId("reopen")).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 60_000 });
});

test("Trust & Safety, six months on: the strike has stopped counting", async ({ browser }) => {
  test.setTimeout(240_000);
  const admin = await as(browser, trust!);
  await clockTo(admin.page, new Date(Date.now() + offset() * 1000 + 181 * 86_400_000));
  await again(admin);
  await openPerson(admin.page, personId);
  await admin.page.locator('[data-tab="enforcement"]').click();
  await expect(admin.page.getByTestId("strikes")).toHaveAttribute("data-renter", "0", { timeout: 30_000 });
});
