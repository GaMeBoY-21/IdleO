import { expect, test, type APIRequestContext } from "@playwright/test";
import { writeFileSync } from "node:fs";
import { API, expectAccessible, linkTo, region, signIn, watchConsole } from "./support";
import { token } from "./journey-support";
import { HOST_URL } from "./sites";

/**
 * A person's own data, on the real stack (ADR 0037, scripts/e2e/agent-online.sh): Your data shows what we hold, the
 * file of everything is made by the job, emailed, and downloaded; a message to support gets its number by email; the
 * web journeys' renter, who by now owns a machine with unpaid earnings, can't delete their account and is told why;
 * and E2E_PRIVACY_USER, with nothing in the way, asks after a fresh sign-in, confirms from the emailed link, and
 * cancels with one click from the next email, which leaves the account as it was. The messages are read from
 * Mailpit's API. The ticket's number goes to E2E_PRIVACY_REPORT, for the admin journey to answer. Found by test id,
 * region and state, and checked against the server, never by the screen's words (web/README.md "Browser tests").
 */
const who = process.env.E2E_WEB_USER ?? "";
const deleting = process.env.E2E_PRIVACY_USER ?? "";
const mailApi = process.env.E2E_MAIL_API ?? "http://localhost:8025/api/v1";
const report = process.env.E2E_PRIVACY_REPORT ?? "";

test.describe.configure({ mode: "serial" });

interface Mail {
  subject: string;
  text: string;
}

/** The newest email to the person whose subject starts so, waiting up to a minute for it. */
async function email(
  request: APIRequestContext,
  subject: string,
  after: number,
  person = who,
): Promise<Mail> {
  const address = `${person}@example.com`;
  for (let tries = 0; tries < 60; tries++) {
    const list = (await (await request.get(`${mailApi}/messages?limit=200`)).json()) as {
      messages: { ID: string; Subject: string; Created: string; To: { Address: string }[] }[];
    };
    const found = list.messages.find(
      (message) =>
        message.To.some((to) => to.Address.toLowerCase() === address) &&
        message.Subject.startsWith(subject) &&
        new Date(message.Created).getTime() >= after,
    );
    if (found) {
      const full = (await (await request.get(`${mailApi}/message/${found.ID}`)).json()) as {
        Subject: string;
        Text: string;
      };
      return { subject: full.Subject, text: full.Text };
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  throw new Error(`no email to ${address} starting "${subject}"`);
}

/** Where the person's deletion stands, as the server has it. */
async function deletionState(request: APIRequestContext, person: string): Promise<string | undefined> {
  const answer = await request.get(`${API}/v1/me/deletion`, {
    headers: { Authorization: `Bearer ${await token(request, person)}` },
  });
  expect(answer.status()).toBe(200);
  return ((await answer.json()) as { request?: { state: string } | null }).request?.state;
}

/** The app's own path in an email's link. */
const pathIn = (text: string, part: string) => {
  const link = text.match(new RegExp(`https?://[^\\s]*${part}[^\\s]*`))?.[0];
  expect(link, `a link to ${part}`).toBeTruthy();
  const url = new URL(link!);
  return `${url.pathname}${url.search}`;
};

test("what we hold, and the file of all of it, made, emailed and downloaded", async ({ page, request }) => {
  expect(who, "E2E_WEB_USER").not.toBe("");
  const finish = watchConsole(page);
  const started = Date.now() - 1000;
  await signIn(page, who, "/account/data/");
  // By now the web journeys' renter has linked a laptop (the hosting journey, which this run always has): what we hold
  // counts it. Not their sessions: nobody rents their own laptop (ADR 0087), and only the sessions shard rents as them.
  await expect(region(page, "held-title").locator('[data-group="hosting"]')).toHaveAttribute(
    "data-held",
    /^[1-9]/,
  );
  await expectAccessible(page);

  await page.getByTestId("make-export").click();
  await expect(page.getByTestId("export")).toHaveAttribute("data-state", /^(requested|ready)$/);
  await expect(page.getByTestId("export")).toHaveAttribute("data-state", "ready", { timeout: 90_000 });
  const ready = await email(request, "Your data is ready to download", started);
  expect(ready.text).toContain("/account/data/");

  const download = page.waitForEvent("download");
  await page.getByTestId("download-export").click();
  const file = await download;
  expect(file.suggestedFilename()).toMatch(/^idleo-data-\d{4}-\d{2}-\d{2}\.zip$/);
  const saved = await file.path();
  const { readFileSync } = await import("node:fs");
  expect(readFileSync(saved).subarray(0, 2).toString("latin1")).toBe("PK");
  finish();
});

test("a message to support is acknowledged by email with its number", async ({ page, request }) => {
  const finish = watchConsole(page);
  const started = Date.now() - 1000;
  await signIn(page, who, "/account/help/");
  await page.getByTestId("topic").selectOption("privacy");
  await page.getByTestId("message").fill("Please tell me what you hold about me.");
  await page.waitForTimeout(3500);
  await page.getByTestId("send").click();
  await expect(page.getByTestId("sent")).toContainText(/#\d+/);
  const number = (await page.getByTestId("sent").textContent())!.match(/#(\d+)/)![1]!;
  const ack = await email(request, `We've got your message (#${number})`, started);
  expect(ack.text).toContain("Reply here, not by email");
  if (report !== "") {
    writeFileSync(report, JSON.stringify({ ticketNumber: Number(number) }));
  }
  await expect(region(page, "sent-title")).toContainText(`#${number}`);
  finish();
});

test("a host with earnings and nowhere to pay them is told to say where, or give them up, before deleting", async ({
  page,
}) => {
  const finish = watchConsole(page);
  await signIn(page, who, "/account/delete/");
  const blocker = page.getByTestId("deletion").locator('[data-blocker="payout-method-needed"]');
  await expect(blocker).toBeVisible();
  await expect(linkTo(blocker, `${HOST_URL}/payout-details/`)).toBeVisible();
  await expect(page.getByTestId("delete-account")).toBeDisabled();
  await expectAccessible(page);
  finish();
});

test("deleting the account: a fresh sign-in, the emailed link, then one click from the next email cancels it", async ({
  page,
  request,
}) => {
  expect(deleting, "E2E_PRIVACY_USER").not.toBe("");
  const finish = watchConsole(page);
  const started = Date.now() - 1000;
  await signIn(page, deleting, "/account/delete/");
  await expect(page.getByTestId("deletion")).toHaveAttribute("data-state", "none");
  await page.getByTestId("delete-account").click();
  await expect(page.getByTestId("deletion")).toHaveAttribute("data-state", "awaiting_confirmation");

  const confirm = await email(request, "Confirm deleting your account", started, deleting);
  await page.goto(pathIn(confirm.text, "/account/delete/confirm/"));
  await page.getByTestId("confirm-deletion").click();
  await expect(page.getByTestId("confirm-deletion")).toHaveCount(0);
  expect(await deletionState(request, deleting)).toBe("scheduled");

  const scheduled = await email(request, "Your account will be deleted on", started, deleting);
  await page.goto(pathIn(scheduled.text, "/account/delete/cancel/"));
  await expect.poll(() => deletionState(request, deleting)).not.toBe("scheduled");

  await page.goto("/account/delete/");
  await expect(page.getByTestId("deletion")).toHaveAttribute("data-state", /^(none|cancelled)$/);
  await expect(page.getByTestId("delete-account")).toBeVisible();
  finish();
});
