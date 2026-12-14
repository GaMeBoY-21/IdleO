import { createHmac } from "node:crypto";
import { expect, test } from "@playwright/test";
import { adminTable, signIn, words } from "./support";
import { ADMIN_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * The inbox against the real stack (ADR 0053), run with the admin journey by scripts/e2e/agent-online.sh, which has put a
 * ticket in it and written a macro: an admin finds it, claims it, answers it with the macro, and it's resolved.
 */
const admin = process.env.E2E_QUEUES_ADMIN;
const ticket = process.env.E2E_QUEUES_TICKET;
const macro = process.env.E2E_QUEUES_MACRO;

function codeNow(secret: string): string {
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
  return ((hash.readUInt32BE(offset) & 0x7fffffff) % 1_000_000).toString().padStart(6, "0");
}

test("inbox, claim, a macro's reply, resolved", async ({ page }) => {
  test.skip(!admin || !ticket || !macro, "run by scripts/e2e/agent-online.sh");
  await signIn(page, admin!, "/admin/inbox/");
  await expect(page.locator('main[data-step="enrol"]')).toBeVisible();
  const secret = (await page.getByTestId("secret").textContent())!.trim();
  await page.locator('[name="totp"]').fill(codeNow(secret));
  await page.getByTestId("check-the-code").click();
  await page.getByTestId("saved").click();

  // In the page, not by loading it again: a reload asks for a code again (the admin session is held in memory only).
  await expect(page.getByTestId("admin-nav")).toBeVisible();
  await page.locator('[name="type"]').selectOption("ticket");
  const rows = () =>
    adminTable(page, "inbox")
      .getByRole("row")
      .filter({ hasText: words(ticket!) });
  const row = rows();
  await expect(row).toBeVisible({ timeout: 30_000 });
  await row.getByTestId("claim").click();
  // Claimed: theirs to let go of now.
  await expect(row.getByTestId("let-go")).toBeVisible();

  await row.getByTestId("macro").click();
  const sheet = page.getByRole("dialog");
  await sheet.locator('[name="macro"]').selectOption({ label: macro! });
  // The macro's text, as agent-online.sh wrote it.
  await expect(sheet).toContainText(words("it's fixed"));
  await sheet.locator('[name="reason"]').fill("answering with the macro");
  await sheet.getByTestId("confirm").click();
  await expect(sheet).toBeHidden();
  await expect(rows()).toHaveCount(0, { timeout: 30_000 });
});
