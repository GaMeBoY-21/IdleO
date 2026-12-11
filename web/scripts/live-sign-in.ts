/**
 * Signs in on production's own sites in a real browser, by the links scripts/go-online/smoke.py gives it on standard input:
 * [{site, url, email}]. Prints a line for each, the site and, if it didn't work, why; exits 1 if any didn't.
 */
import { readFileSync } from "node:fs";
import { chromium } from "@playwright/test";

type Visit = { site: string; url: string; email: string };

const visits = JSON.parse(readFileSync(0, "utf8")) as Visit[];
const browser = await chromium.launch();
let failed = false;
for (const { site, url, email } of visits) {
  // A context of its own, so that each site signs in from nothing.
  const page = await (await browser.newContext()).newPage();
  try {
    const { origin } = new URL(url);
    // What the site keeps when it sends a link, so that opening it here doesn't ask for the address again.
    await page.addInitScript((address) => localStorage.setItem("idleo.emailForSignIn", address), email);
    await page.goto(url);
    await page.waitForURL((at) => at.origin === origin && !at.pathname.startsWith("/sign-in/"), {
      timeout: 45_000,
    });
    await page.getByRole("heading", { level: 1 }).first().waitFor({ timeout: 20_000 });
    // Still signed in after a reload: the site didn't send the visitor back.
    await page.reload();
    await page.getByRole("heading", { level: 1 }).first().waitFor({ timeout: 20_000 });
    const { pathname } = new URL(page.url());
    if (pathname.startsWith("/sign-in/")) {
      throw new Error("a reload signed out again");
    }
    console.log(site);
  } catch (problem) {
    failed = true;
    const heading = await page
      .getByRole("heading", { level: 1 })
      .first()
      .textContent({ timeout: 1000 })
      .catch(() => null);
    // Never the address, which holds the link's code.
    const why = problem instanceof Error ? (problem.message.split("\n")[0] ?? "") : "unknown";
    console.log(`${site} ${why.replaceAll(/https?:\S+/g, "…")} (the page says "${heading ?? "nothing"}")`);
  } finally {
    await page.context().close();
  }
}
await browser.close();
process.exit(failed ? 1 : 0);
