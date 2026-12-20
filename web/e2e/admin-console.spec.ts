import { readFileSync } from "node:fs";
import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as admin from "./fixtures-admin";
import { routes } from "./fixtures-admin-routes";
import {
  adminTable,
  codesShown,
  expectAccessible,
  fakeApi,
  onPhone,
  openFolds,
  signIn,
  type Answer,
  watchConsole,
  words,
} from "./support";
import { ADMIN_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * The console's finish (ADR 0057): keyboard-first, the one table, bulk from any list, one look and its budgets, across
 * every screen. The API answers from fixtures.
 */

const SCREENS = [
  ...readFileSync(new URL("../src/features/admin/AdminConsole.tsx", import.meta.url), "utf8").matchAll(
    /\{ href: "(\/admin\/[^"]*)", label: "([^"]+)"/g,
  ),
].map((match) => ({ href: match[1]!, label: match[2]! }));

async function open(page: Page, path: string, overrides: Record<string, Answer> = {}) {
  await fakeApi(page, routes(overrides));
  await signIn(page, "asha", path);
  await expect(page.getByTestId("admin-nav")).toBeVisible();
}

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

test.describe("keys", () => {
  test("g then a letter goes to each screen, / searches the list, ? says every key and the runbook", async ({
    page,
  }) => {
    await open(page, "/admin/");
    await expect(page.getByTestId("at-a-glance")).toBeVisible();
    const at = (path: string) => expect(page).toHaveURL((url) => url.pathname === path);
    for (const [key, path] of [
      ["i", "/admin/inbox/"],
      ["u", "/admin/users/"],
      ["h", "/admin/hosts/"],
      ["s", "/admin/sessions/"],
      ["m", "/admin/money/"],
      ["a", "/admin/approvals/"],
      ["c", "/admin/"],
    ] as const) {
      await page.keyboard.press("g");
      await page.keyboard.press(key);
      await at(path);
      await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    }
    await page.keyboard.press("g");
    await page.keyboard.press("u");
    await at("/admin/users/");
    await page.keyboard.press("/");
    await expect(page.locator("main form[role=search] input").first()).toBeFocused();
    // Typing is typing: a key that means something elsewhere just goes in the field.
    await page.keyboard.type("gi");
    await at("/admin/users/");
    await page.locator("main form[role=search] input").first().blur();
    await page.keyboard.press("?");
    const panel = page.getByRole("dialog");
    await expect(panel).toContainText(words("g then i"));
    await expect(panel).toContainText(words("Next, previous row"));
    await expect(panel.locator('a[href$="docs/runbooks/granting-credits.md"]')).toBeVisible();
    await expectAccessible(page);
    await page.keyboard.press("Escape");
    await expect(panel).toBeHidden();
  });

  test("a list's keys work in any list: next, previous and open", async ({ page }) => {
    await open(page, "/admin/users/");
    const table = adminTable(page, "users");
    await expect(table.getByRole("row").nth(1)).toBeVisible();
    await page.keyboard.press("j");
    await expect(table.locator("tr[aria-current=true]")).toHaveCount(1);
    await page.keyboard.press("Enter");
    await expect(page).toHaveURL(/id=/);
  });

  test("a sheet traps focus, Esc closes it and focus goes back", async ({ page }) => {
    await open(page, "/admin/flags/");
    const trigger = page.getByTestId("pause").first();
    await trigger.focus();
    await page.keyboard.press("Enter");
    const sheet = page.getByRole("dialog");
    await expect(sheet).toBeVisible();
    for (let press = 0; press < 12; press += 1) {
      await page.keyboard.press("Tab");
      expect(await sheet.evaluate((element) => element.contains(document.activeElement))).toBe(true);
    }
    await page.keyboard.press("Escape");
    await expect(sheet).toBeHidden();
    await expect(trigger).toBeFocused();
  });
});

/** Everything on the page a person could operate, as text for a report. */
const operable = `a[href], button:not([disabled]), input:not([disabled]):not([type=hidden]), select:not([disabled]), textarea:not([disabled]), summary, [tabindex="0"]:not([role=tablist])`;

test.describe("every screen", () => {
  for (const screen of SCREENS) {
    test(`${screen.label}: Tab reaches every control, shows focus, traps nothing, and no code goes unexplained`, async ({
      page,
    }, info) => {
      test.skip(onPhone(info), "Tab is a desktop's: the phone's checks are below");
      await open(page, screen.href);
      await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
      await page.waitForLoadState("networkidle");
      await openFolds(page);
      const total = await page.locator(operable).evaluateAll(
        (found) =>
          found.filter((element) => {
            const box = element.getBoundingClientRect();
            return box.width > 0 && box.height > 0 && element.checkVisibility();
          }).length,
      );
      const reached = new Set<number>();
      const seenWithoutRing: string[] = [];
      await page.evaluate(() => {
        document
          .querySelectorAll("*")
          .forEach((element, index) => element.setAttribute("data-tabbed", String(index)));
      });
      let stuck = 0;
      let last = "";
      // A date field takes three stops of its own, and a month field two.
      const dates = await page.locator("input[type=date],input[type=month]").count();
      for (let press = 0; press < total + 5 + 3 * dates; press += 1) {
        await page.keyboard.press("Tab");
        const at = await page.evaluate(() => {
          const element = document.activeElement as HTMLElement | null;
          if (!element || element === document.body) {
            return null;
          }
          const style = getComputedStyle(element);
          return {
            id: element.getAttribute("data-tabbed") ?? "",
            date: element instanceof HTMLInputElement && ["date", "month"].includes(element.type),
            ring: style.outlineStyle !== "none" && style.outlineWidth !== "0px",
            what: `${element.tagName} ${element.getAttribute("aria-label") ?? element.textContent.slice(0, 40)}`,
          };
        });
        if (!at) {
          continue;
        }
        stuck = at.id === last && !at.date ? stuck + 1 : 0;
        expect(stuck, `focus stuck on ${at.what}`).toBeLessThan(2);
        last = at.id;
        reached.add(Number(at.id));
        // A date field shows its focus on the part being edited.
        if (!at.ring && !at.date) {
          seenWithoutRing.push(at.what);
        }
      }
      expect(seenWithoutRing, "focus isn't visible on these").toEqual([]);
      const unreached = await page.locator(operable).evaluateAll(
        (found, tabbed) =>
          found
            .filter((element) => {
              const box = element.getBoundingClientRect();
              return (
                box.width > 0 &&
                box.height > 0 &&
                element.checkVisibility() &&
                !element.closest('[tabindex="-1"]') &&
                !tabbed.includes(Number(element.getAttribute("data-tabbed")))
              );
            })
            .map((element) => `${element.tagName} ${element.textContent.slice(0, 40)}`),
        [...reached],
      );
      expect(unreached, "Tab never reached these").toEqual([]);

      expect(await codesShown(page), "codes shown without words").toEqual([]);
    });
  }

  for (const screen of SCREENS) {
    test(`${screen.label}: axe reports nothing, on the screen or in any sheet it opens`, async ({
      page,
    }, info) => {
      test.skip(onPhone(info), "the phone's screens have their own checks");
      await open(page, screen.href);
      await page.waitForLoadState("networkidle");
      await expectAccessible(page);
      const names = await page
        .locator("main button:visible")
        .evaluateAll((buttons) => [...new Set(buttons.map((button) => button.textContent.trim()))]);
      for (const name of names.filter(Boolean).slice(0, 10)) {
        const button = page.locator("main button:visible").filter({ hasText: name }).first();
        if (!(await button.isEnabled().catch(() => false))) {
          continue;
        }
        await button.click({ timeout: 2_000 }).catch(() => undefined);
        const sheet = page.getByRole("dialog");
        if (await sheet.isVisible().catch(() => false)) {
          await expectAccessible(page);
          await page.keyboard.press("Escape");
          await expect(sheet).toBeHidden();
        }
      }
    });
  }
});

test.describe("the one table", () => {
  test("columns reorder, resize and pin, rows change density, and it's kept for this admin", async ({
    page,
  }, info) => {
    test.skip(onPhone(info), "a desktop's");
    const saved: unknown[] = [];
    await open(page, "/admin/users/", {
      "/admin/v1/table-settings/[^/]+": (_call, request) => {
        saved.push(request.postDataJSON());
        return { json: request.postDataJSON() as object };
      },
    });
    const table = adminTable(page, "users");
    const first = () => table.getByRole("columnheader").nth(1);
    // The selection column arrives with the admin's permissions and shifts every heading's place by one: wait for it.
    await expect(table.getByRole("checkbox").first()).toBeVisible();
    const before = await first().innerText();
    await page.getByTestId("columns").click();
    const second = await table.getByRole("columnheader").nth(2).getAttribute("data-index");
    const controls = page.locator(`fieldset [data-index="${second}"]`);
    await controls.getByTestId("earlier").click();
    await expect(first()).not.toHaveText(before);
    await controls.getByTestId("pin").click();
    await expect(first()).toHaveCSS("position", "sticky");
    await controls.getByTestId("wider").click();
    await page.getByTestId("compact-rows").click();
    await expect(page.getByTestId("compact-rows")).toHaveAttribute("aria-pressed", "true");
    await expect.poll(() => saved.length).toBeGreaterThanOrEqual(4);
    expect(saved.at(-1)).toMatchObject({ density: "compact", pinned: [expect.any(String)] });
    expect(Object.keys((saved.at(-1) as { widths: object }).widths)).toHaveLength(1);
  });

  test("the settings a person kept are what they find, and headers stay in view", async ({ page }, info) => {
    test.skip(onPhone(info), "a desktop's");
    await open(page, "/admin/users/", {
      "/admin/v1/table-settings": {
        json: { tables: { users: { order: [], widths: {}, pinned: ["Status"], density: "compact" } } },
      },
    });
    const table = adminTable(page, "users");
    await expect(table.getByRole("columnheader").nth(1)).toContainText(words(/status/i));
    await expect(table.getByRole("columnheader").nth(1)).toHaveCSS("position", "sticky");
    await expect(table.getByRole("columnheader").nth(2)).toHaveCSS("top", "0px");
  });

  test("sorts by several columns: Shift adds one, and the server is asked for them all", async ({
    page,
  }, info) => {
    test.skip(onPhone(info), "a desktop's");
    await open(page, "/admin/sessions/");
    const asked = () =>
      page.waitForRequest(
        (request) =>
          new URL(request.url()).pathname === "/admin/v1/sessions" && request.url().includes("sort="),
      );
    const table = adminTable(page, "sessions");
    let request = asked();
    await table.locator('th[data-sort="state"] button').click();
    expect(new URL((await request).url()).searchParams.get("sort")).toBe("state:desc");
    request = asked();
    await table.locator('th[data-sort="createdAt"] button').click({ modifiers: ["Shift"] });
    expect(new URL((await request).url()).searchParams.get("sort")).toBe("state:desc,createdAt:desc");
    await expect(table.locator('th[data-sort="createdAt"] button')).toContainText("2");
    await expect(table.locator('th[data-sort="state"]')).toHaveAttribute("aria-sort", "descending");
  });

  test("an id is copied with one click", async ({ page, context }, info) => {
    test.skip(onPhone(info), "a desktop's");
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    await open(page, "/admin/sessions/");
    await page.getByTestId("copy-id").first().click();
    const copied = await page.evaluate(() => navigator.clipboard.readText());
    expect(copied).toMatch(/^[0-9a-f-]{36}$/);
    await expect(page.locator('[data-testid="copy-id"][data-state="copied"]')).toBeVisible();
  });
});

test.describe("bulk from any list", () => {
  test("a list that allows it selects, previews, types the count and runs; one that doesn't has no boxes", async ({
    page,
  }, info) => {
    test.skip(onPhone(info), "a desktop's");
    const asked: unknown[] = [];
    await open(page, "/admin/users/", {
      "/admin/v1/queue/bulk/preview": (_call, request) => {
        asked.push(request.postDataJSON());
        return { json: admin.bulkPreviewOfAList };
      },
      "/admin/v1/queue/bulk": { json: admin.bulkRunning },
      [`/admin/v1/queue/bulk/${admin.bulkRunning.id}`]: { json: admin.bulkRunning },
    });
    await page.getByTestId("select-row").first().check();
    const bar = page.getByTestId("bulk");
    const offered = bar.locator('[name="do"] option');
    await expect(offered).toHaveCount(2);
    expect(
      await offered.evaluateAll((options) => options.map((option) => (option as HTMLOptionElement).value)),
    ).toEqual(["tag", "warn"]);
    await bar.locator('[name="value"]').fill("vip");
    await bar.getByTestId("preview").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toBeVisible();
    expect(asked[0]).toMatchObject({ list: "users", action: { kind: "tag", tag: "vip" } });
    await expect(sheet).toContainText(words("not tagged → tagged"));
    await sheet.locator('[name="reason"]').fill("Tagging our best renters");
    await sheet.getByTestId("typed").fill("1");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByRole("status").filter({ hasText: words("Finished") })).toBeVisible();
    await expect(page.getByTestId("undo")).toBeVisible();

    await page.keyboard.press("g");
    await page.keyboard.press("a");
    await expect(page).toHaveURL((url) => url.pathname === "/admin/approvals/");
    await expect(adminTable(page, "approvals")).toBeVisible();
    await expect(page.getByTestId("select-row")).toHaveCount(0);
  });
});

test.describe("on a phone, for an incident", () => {
  for (const path of [
    "/admin/inbox/",
    "/admin/approvals/",
    "/admin/markets/",
    "/admin/sanctions/",
    "/admin/flags/",
    "/admin/",
  ] as const) {
    test(`${path} fits at 390 px, nothing sideways, every control big enough`, async ({ page }, info) => {
      test.skip(!onPhone(info), "a phone's");
      await page.setViewportSize({ width: 390, height: 844 });
      await open(page, path);
      await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
      await page.waitForLoadState("networkidle");
      const sideways = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      expect(sideways, "the page scrolls sideways by").toBeLessThanOrEqual(0);
      const small = await page
        .locator("main button:visible, main a:visible, main select:visible")
        .evaluateAll((found) =>
          found
            .filter((element) => {
              const box = element.getBoundingClientRect();
              return box.height > 0 && box.height < 24;
            })
            .map((element) => element.textContent.slice(0, 30)),
        );
      expect(small, "controls too small to tap").toEqual([]);
      await expectAccessible(page);
    });
  }

  test("the control room's health panel can be read on a phone", async ({ page }, info) => {
    test.skip(!onPhone(info), "a phone's");
    await page.setViewportSize({ width: 390, height: 844 });
    await open(page, "/admin/");
    const checks = page.getByTestId("checks");
    await expect(checks).toBeVisible();
    const box = await checks.boundingBox();
    expect(box!.x + box!.width).toBeLessThanOrEqual(390);
  });
});

test.describe("motion", () => {
  test("is respected: with reduced motion, a sheet appears without animating", async ({ page }, info) => {
    test.skip(onPhone(info), "a desktop's");
    await page.emulateMedia({ reducedMotion: "reduce" });
    await open(page, "/admin/flags/");
    await page.getByTestId("pause").first().click();
    const name = await page
      .getByRole("dialog")
      .evaluate((element) => getComputedStyle(element).animationDuration);
    expect(Number.parseFloat(name)).toBeLessThanOrEqual(0.001);
  });
});
