import { expect, test, type Page } from "@playwright/test";
import { createHmac } from "node:crypto";
import { writeFileSync } from "node:fs";
import { ADMIN_URL, APP_URL, HOST_URL } from "./sites";
import { adminTable, linkTo, region, signIn, typeToConfirm, words } from "./support";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * The admin console against the real stack (ADR 0027), run by scripts/e2e/agent-online.sh, which makes
 * E2E_ADMIN_USER an admin with `grant-admin`, leaves E2E_PENDING_HOST enrolled, connected and listed but not
 * activated, and books E2E_RUNNING_SESSION for E2E_WEB_USER, running since E2E_RUNNING_SINCE (epoch milliseconds).
 * One page throughout: the admin session lives only in its memory, as it does for a person. Once the session is
 * force-stopped, its renter rates it and reports a problem in a browser of their own, the admin refunds part of the
 * report, the renter's credit and history show the refund, and the host's owner (E2E_HOST_OWNER) finds a line for it
 * in their earnings (ADR 0028). The script then reads each action's audit row, and the refund's ledger entries.
 */
const adminUser = process.env.E2E_ADMIN_USER;
const pendingHost = process.env.E2E_PENDING_HOST;
const runningSession = process.env.E2E_RUNNING_SESSION;
const webUser = process.env.E2E_WEB_USER;
const hostOwner = process.env.E2E_HOST_OWNER;
const runningSince = Number(process.env.E2E_RUNNING_SINCE);
/** A second admin, who approves what must not rest on one person (ADR 0051). */
const secondAdmin = process.env.E2E_SECOND_ADMIN;

/** RFC 6238: the authenticator's code for the base32 secret now, from a fresh 30-second step. */
async function freshCode(secret: string, page: Page): Promise<string> {
  // A code is accepted once per step, and one typed near a step's end may land in the next: start a step afresh.
  const into = (Date.now() / 1000) % 30;
  if (into > 24) {
    await page.waitForTimeout((30 - into + 0.5) * 1000);
  }
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const char of secret) {
    bits += alphabet.indexOf(char).toString(2).padStart(5, "0");
  }
  const key = Buffer.from(bits.match(/.{8}/g)!.map((byte) => Number.parseInt(byte, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 1000 / 30)));
  const hash = createHmac("sha1", key).update(counter).digest();
  const offset = hash[19]! & 0x0f;
  const binary = (hash.readUInt32BE(offset) & 0x7fffffff) % 1_000_000;
  return binary.toString().padStart(6, "0");
}

/** To a section from the sidebar, by its address, and its page drawn. */
async function go(page: Page, href: string) {
  await linkTo(page.getByTestId("admin-nav"), href).click();
  await expect(page).toHaveURL((url) => url.pathname === href);
  await expect(page.getByRole("main").getByRole("heading", { level: 1 })).toBeVisible();
}

/** The list's search: `text` in its field, then its own button. */
async function search(page: Page, field: string, text: string) {
  const form = page.getByRole("search").filter({ has: page.locator(`[name="${field}"]`) });
  await form.locator(`[name="${field}"]`).fill(text);
  await form.locator('button[type="submit"]').click();
}

/** The address as an admin reads it (ADR 0051). */
const masked = (user: string) => `${user.slice(0, 2)}•••@example.com`;

/** Whenever the console asks for a recent factor, gives one, and the action goes on by itself. */
async function answerStepUp(page: Page, secret: string) {
  // The step-up is the one dialog with a code in it.
  const dialog = page.getByRole("dialog").filter({ has: page.locator('[name="totp"]') });
  await page.addLocatorHandler(dialog, async () => {
    // A code works once for its step, and the sign-in may have spent this one.
    await page.waitForTimeout(31_000);
    await dialog.locator('[name="totp"]').fill(await freshCode(secret, page));
    await dialog.locator('button[type="submit"]').click();
    await expect(dialog).toBeHidden({ timeout: 30_000 });
  });
}

/** Enrols an admin at their first visit, and returns their authenticator's secret. */
async function enrol(page: Page): Promise<string> {
  await expect(page.locator('main[data-step="enrol"]')).toBeVisible();
  const secret = (await page.getByTestId("secret").textContent())!.trim();
  await page.locator('[name="totp"]').fill(await freshCode(secret, page));
  await page.getByTestId("check-the-code").click();
  await expect(page.getByTestId("recovery-codes").getByRole("listitem")).toHaveCount(10);
  await page.getByTestId("saved").click();
  await answerStepUp(page, secret);
  return secret;
}

/** Signs back in with a code after a reload, as the session lives only in the page's memory. */
async function enterAgain(page: Page, secret: string) {
  await expect(page.locator('main[data-step="sign-in"]')).toBeVisible();
  await page.waitForTimeout(31_000);
  await page.locator('[name="totp"]').fill(await freshCode(secret, page));
  await page.getByTestId("sign-in").click();
  await expect(page.getByTestId("admin-nav")).toBeVisible();
}

/** The open action sheet, with `reason`: then its confirm button, and it closes. */
async function confirmIn(page: Page, reason: string) {
  const sheet = page.getByRole("dialog").filter({ has: page.getByTestId("confirm") });
  await sheet.locator('[name="reason"]').fill(reason);
  await sheet.getByTestId("confirm").click();
  await expect(sheet).toBeHidden({ timeout: 30_000 });
}

/** An amount shown as ₹1,234.56, in whole paise, read without going through floating point. */
function paise(shown: string): number {
  const [rupees = "0", fraction = "00"] = shown.replace(/[^\d.]/g, "").split(".");
  return Number(rupees) * 100 + Number(fraction.padEnd(2, "0").slice(0, 2));
}

/** Paise as the app shows them: 12 is ₹0.12, never through floating point. */
const shown = (value: number) => `₹${Math.floor(value / 100)}.${String(value % 100).padStart(2, "0")}`;

/** A figure of the report's page (`data-figure`: paid, commission, from-commission, from-hosts), as paise. */
async function figure(page: Page, name: string): Promise<number> {
  return paise((await page.locator(`[data-figure="${name}"]`).first().textContent()) ?? "");
}

test("an admin enrols a second factor, then activates a host, grants credit and stops a session, and refunds a report", async ({
  page,
  browser,
  baseURL,
}) => {
  test.skip(
    !adminUser || !secondAdmin || !pendingHost || !runningSession || !webUser || !hostOwner || !runningSince,
    "needs scripts/e2e/agent-online.sh",
  );
  const report: Record<string, unknown> = {};

  let adminSecret = "";

  await test.step("enrol TOTP and reach the control room", async () => {
    await signIn(page, adminUser!, "/admin/");
    await expect(page.locator('main[data-step="enrol"]').getByRole("img")).toBeVisible();
    adminSecret = await enrol(page);
    await expect(page.getByTestId("at-a-glance")).toBeVisible();
    // The rollup runs within a minute of the stack starting, long before this; its agents are connected.
    const streams = page
      .getByTestId("checks")
      .getByRole("listitem")
      .filter({ hasText: words("agent streams") });
    await expect(streams).toContainText(words(/[1-9]\d* agents? connected/), { timeout: 70_000 });
    const online = Number((await streams.textContent())!.match(/(\d+) agents? connected/)![1]);
    report.dashboard = { agentsConnected: online };
  });

  await test.step("activate a pending host", async () => {
    await go(page, "/admin/hosts/");
    await search(page, "query", pendingHost!);
    await adminTable(page, "hosts").locator('a[href^="/admin/hosts/?"][href*="id="]').first().click();
    // Its status, wherever the record opens: in the panel beside the list, or as its own page.
    await expect(page.getByRole("definition").locator('[data-state="pending"]')).toBeVisible();
    await page.getByTestId("activate").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("ok");
    await sheet.getByTestId("confirm").click();
    // Too short a reason is refused in the sheet, and nothing is sent.
    await expect(sheet.locator('[name="reason"]')).toHaveAttribute("aria-invalid", "true");
    await confirmIn(page, "passed the end-to-end checks");
    await expect(adminTable(page, "status-history")).toContainText(words("pending → active"));
    report.activated = pendingHost;
  });

  const approverPage = await (
    await browser.newContext({ baseURL, viewport: { width: 1280, height: 800 } })
  ).newPage();

  await test.step("the second admin signs in", async () => {
    await signIn(approverPage, secondAdmin!, "/admin/");
    await enrol(approverPage);
    await expect(approverPage.getByTestId("at-a-glance")).toBeVisible();
  });

  await test.step("grant credit, a second admin approves it, and see it in the audit log", async () => {
    const openUser = async () => {
      await go(page, "/admin/users/");
      await search(page, "query", `${webUser}@example.com`);
      await adminTable(page, "users").locator('a[href^="/admin/users/?"][href*="id="]').first().click();
    };
    await openUser();
    await page.getByTestId("grant-credit").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="amount"]').fill("1001.25");
    await expect(sheet).toContainText(words("₹1,001.25 of free credit is added to their wallet."));
    await sheet.locator('[name="reason"]').fill("end-to-end admin grant");
    await sheet.getByTestId("confirm").click();
    // More than an admin gives alone (ADR 0083), so it waits for another.
    await expect(sheet.getByTestId("asked")).toBeVisible();
    await sheet.getByTestId("done").click();
    // Nothing has moved yet, and whoever asked can't approve it.
    await expect(adminTable(page, "credit-grants")).not.toContainText(words("end-to-end admin grant"));

    await go(approverPage, "/admin/approvals/");
    const request = adminTable(approverPage, "approvals")
      .getByRole("row")
      .filter({ hasText: words("end-to-end admin grant") });
    await expect(request).toContainText(words("Credit: grant"));
    await request.getByTestId("approve").click();
    await confirmIn(approverPage, "the second admin checked it");

    await page.reload();
    await enterAgain(page, adminSecret);
    await openUser();
    await expect(adminTable(page, "credit-grants")).toContainText(words("end-to-end admin grant"));
    await go(page, "/admin/audit/");
    // The log's own search; the access log below has one of its own.
    await search(page, "action", "credit.");
    const row = adminTable(page, "audit")
      .getByRole("row")
      .filter({ hasText: words("end-to-end admin grant") });
    await expect(row).toHaveCount(1);
    await expect(row).toContainText(words("Credit: grant"));
    await expect(row).toContainText(masked(adminUser!));
    await expect(row).toContainText(words("Amount: ₹1,001.25"));
    report.granted = { user: `${webUser}@example.com`, paise: 100_125 };
  });

  await test.step("force-stop a running session", async () => {
    await go(page, "/admin/sessions/");
    await search(page, "session", runningSession!);
    await adminTable(page, "sessions").locator('a[href^="/admin/sessions/?"][href*="id="]').first().click();
    await expect(page.getByRole("definition").locator('[data-state="RUNNING"]')).toBeVisible({
      timeout: 30_000,
    });
    // Let it run past a minute first: a session is rated and its minutes are charged only once it has.
    const toWait = runningSince + 75_000 - Date.now();
    if (toWait > 0) {
      await page.waitForTimeout(toWait);
    }
    await page.getByTestId("force-stop").click();
    await confirmIn(page, "end-to-end force stop");
    await expect(page.getByRole("definition").locator('[data-state="COMPLETED"]')).toBeVisible({
      timeout: 120_000,
    });
    await expect(page.getByTestId("timeline")).toContainText(words("Stopped by an operator"));
    report.stopped = runningSession;
  });

  // The renter on the renter app (ADR 0058); the host's owner signs in on the host site below.
  const renterPage = await (
    await browser.newContext({ baseURL: APP_URL, viewport: { width: 1280, height: 800 } })
  ).newPage();
  const ownerPage = await (
    await browser.newContext({ baseURL, viewport: { width: 1280, height: 800 } })
  ).newPage();
  let refund = 0;

  await test.step("the renter rates the stopped session with one tap, then reports a problem with it", async () => {
    await signIn(renterPage, webUser!, `/session/?id=${runningSession}`);
    await expect(renterPage.getByTestId("session")).toHaveAttribute("data-state", "COMPLETED", {
      timeout: 60_000,
    });
    // The control plane notes the session's end a moment after it changes; the app asks again until it has.
    const rating = region(renterPage, "rating-title");
    const three = rating.locator('button[value="3"]');
    await expect(three).toBeEnabled({ timeout: 30_000 });
    await three.click();
    await expect(rating).toHaveAttribute("data-rated", "true");
    await expect(three).toHaveAttribute("aria-pressed", "true");
    // The comment waits behind its button.
    await renterPage.getByTestId("edit-comment").click();
    await renterPage.locator("#rating-comment").fill("end-to-end rating comment");
    const save = rating.locator('button[type="submit"]');
    await save.click();
    await expect(save).toBeDisabled();
    // A reload shows what the server kept.
    await renterPage.reload();
    await expect(rating).toHaveAttribute("data-rated", "true");
    await expect(three).toHaveAttribute("aria-pressed", "true");

    await renterPage.getByTestId("report").click();
    const sheet = renterPage.getByRole("dialog");
    await sheet.locator('button[value="charged_wrong"]').click();
    await sheet.getByRole("textbox").fill("end-to-end report");
    await sheet.locator('button[type="submit"]').click();
    // What we promise, word for word.
    await expect(sheet.getByTestId("done")).toBeVisible();
    await expect(sheet).toContainText(words("We'll reply within 2 days."));
    await sheet.getByTestId("done").click();
    await expect(linkTo(renterPage, "/account/reports/")).toBeVisible();
    report.rated = { stars: 3 };
  });

  await test.step("the admin finds the report and refunds part of it, the commission first", async () => {
    await go(page, "/admin/disputes/");
    const row = adminTable(page, "reports")
      .getByRole("row")
      .filter({ hasText: words(runningSession!) });
    await expect(row.locator('[data-state="open"]')).toBeVisible();
    await row.locator('a[href^="/admin/disputes/?"][href*="id="]').first().click();
    await expect(page.getByText(words("end-to-end report"))).toBeVisible();
    await expect(page.getByText(words("end-to-end rating comment"))).toBeVisible();
    await expect(page.getByTestId("timeline")).toBeVisible();
    await expect(adminTable(page, "report-settlements")).toBeVisible();
    const paid = await figure(page, "paid");
    const commission = await figure(page, "commission");
    // One more than the platform's commission: it gives all it kept, and the host one paisa.
    refund = commission + 1;
    expect(paid).toBeGreaterThan(refund);
    await page.getByTestId("refund").click();
    const sheet = page.getByRole("dialog");
    const amount = sheet.locator('[name="amount"]');
    // More than the session cost is refused in the sheet, and nothing is sent.
    await amount.fill(`${Math.floor((paid + 1) / 100)}.${String((paid + 1) % 100).padStart(2, "0")}`);
    await sheet.locator('[name="reason"]').fill("end-to-end refund");
    // It can't be undone, so its short name is typed too.
    await typeToConfirm(sheet);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toContainText(words("can't be more than the session cost"));
    await amount.fill(`${Math.floor(refund / 100)}.${String(refund % 100).padStart(2, "0")}`);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden({ timeout: 30_000 });
    await expect(page.getByTestId("decided")).toBeVisible();
    expect(await figure(page, "from-commission")).toBe(commission);
    expect(await figure(page, "from-hosts")).toBe(1);
    expect(await figure(page, "paid")).toBe(paid - refund);
    report.refund = { paid, commission, refund, fromCommission: commission, fromHosts: 1 };
  });

  await test.step("the renter's session, credit and history show the refund", async () => {
    await renterPage.reload();
    const row = linkTo(renterPage, "/account/reports/");
    await expect(row).toContainText(words(`${shown(refund)} refunded`), { timeout: 30_000 });
    await expect(row).toContainText(words("end-to-end refund"));
    await renterPage.goto("/credit/");
    // The refund's line: credit back, beside the session it came from.
    const entry = renterPage
      .getByRole("row")
      .filter({ has: linkTo(renterPage, `/session/?id=${runningSession}`) })
      .filter({ hasText: words(`+${shown(refund)}`) });
    await expect(entry.first()).toBeVisible();
    await renterPage.goto("/account/reports/");
    await expect(
      region(renterPage, "reports-title")
        .getByRole("listitem")
        .filter({ hasText: words("The charge looks wrong") }),
    ).toContainText(words(`Report resolved: ${shown(refund)} refunded`));
  });

  await test.step("the host's owner finds the refund as a line of their earnings, and nothing about the renter", async () => {
    await signIn(ownerPage, hostOwner!, "/earnings/", HOST_URL);
    // A row of the earnings table.
    const line = ownerPage.locator('[data-kind="refunded_to_renter"]').first();
    await expect(line).toContainText(words("Taken back −₹0.01"));
    await expect(ownerPage.locator("main")).not.toContainText(words(webUser!));
    await expect(ownerPage.locator("main")).not.toContainText(words("end-to-end"));
    report.hostLine = { amountPaise: -1 };
  });

  // The privacy journey's message (ADR 0037): open in Tickets by its number, answered, emailed to the person.
  const ticketNumber = process.env.E2E_TICKET_NUMBER;
  if (ticketNumber) {
    await test.step(`ticket #${ticketNumber} is answered from Tickets`, async () => {
      await go(page, "/admin/tickets/");
      await adminTable(page, "tickets")
        .getByRole("link")
        .filter({ hasText: words(`#${ticketNumber}`) })
        .first()
        .click();
      await expect(page.getByText(words("Please tell me what you hold about me."))).toBeVisible();
      // Nobody asked to delete the account, or the request was cancelled.
      await expect(page.getByTestId("privacy-request")).toContainText(words(/Never asked for|cancelled/));
      await page
        .locator('[name="answer"]')
        .fill("We've had a look at your request: your file is in Account, Your data.");
      await page.getByTestId("send-the-answer").click();
      await expect(page.locator('li[data-author="admin"]').first()).toBeVisible();
    });
  }

  // Money in (ADR 0039): the payments journey's refund request approved, its chargeback's evidence read, and today's
  // payments compared with Razorpay.
  if (process.env.E2E_REFUND_NOTE) {
    await test.step("a refund of bought credit is approved and goes back to where it was paid from", async () => {
      await go(page, "/admin/refunds/");
      const row = adminTable(page, "refunds")
        .getByRole("row")
        .filter({ hasText: words(process.env.E2E_REFUND_NOTE!) });
      await row.getByTestId("approve").click();
      const sheet = page.getByRole("dialog");
      await expect(sheet.locator('[name="amount"]')).toHaveValue("200.00");
      await sheet.locator('[name="reason"]').fill("end-to-end refund approval");
      await typeToConfirm(sheet);
      await sheet.getByTestId("confirm").click();
      await expect(sheet).toBeHidden();
    });
  }
  if (process.env.E2E_CHARGEBACK) {
    await test.step("a chargeback shows its evidence and the date it's due", async () => {
      await go(page, "/admin/chargebacks/");
      // Its row's link goes by our own id, and says Razorpay's.
      await adminTable(page, "chargebacks")
        .locator('a[href^="/admin/chargebacks/?"]')
        .filter({ hasText: words(process.env.E2E_CHARGEBACK!) })
        .click();
      // What to do, word for word, and the payment it's about.
      await expect(page.getByText(words(/^Submit the evidence in Razorpay's dashboard/))).toBeVisible();
      await expect(page.getByTestId("payment")).toBeVisible();
    });
    await test.step("today's payments are compared with Razorpay, and nothing disagrees", async () => {
      await go(page, "/admin/payments/");
      await page.getByTestId("run-a-day-now").click();
      await confirmIn(page, "end-to-end reconciliation");
      // The only run on this stack: the nightly one runs at 03:15.
      await expect(adminTable(page, "payment-runs").getByRole("row")).toHaveCount(2, {
        timeout: 30_000,
      });
      // Nothing disagrees: the open mismatches are none.
      await expect(page.getByTestId("empty").filter({ hasText: words("Nothing open") })).toBeVisible();
    });
  }

  if (process.env.E2E_ADMIN_REPORT) {
    writeFileSync(process.env.E2E_ADMIN_REPORT, JSON.stringify(report, null, 2));
  }
});
