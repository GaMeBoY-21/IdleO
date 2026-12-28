import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import { capture, expectAccessible, fakeApi, region, signIn, watchConsole, type Answer } from "./support";

/** Account → Secrets (ADR 0088), every state. The API answers from fixtures; no value here is a real token. */

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me(), etag: '"3"' },
  "/v1/me/notifications": { json: data.notificationChoices() },
  "/v1/secrets": { json: data.secrets() },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.asha.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  ...overrides,
});

const VALUE = "made-up-for-this-test";
const list = (page: Page) => region(page, "secrets-title");
const form = (page: Page) => page.getByRole("form");

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

test("lists secrets by name, with the truth about them beside the field", async ({ page }, info) => {
  await fakeApi(page, signedIn());
  await signIn(page, "asha", "/account/secrets/");
  await expect(list(page).locator("tbody").getByRole("row")).toHaveCount(2);
  await expect(list(page)).toContainText(data.secrets().secrets[0]!.name);
  await expect(form(page).getByTestId("secret-warning")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "secrets");
});

test("while they load, with none, and when they can't be loaded", async ({ page }, info) => {
  await fakeApi(page, signedIn({ "/v1/secrets": "hold" }));
  await signIn(page, "asha", "/account/secrets/");
  await expect(list(page).getByRole("status")).toBeVisible();
  await capture(page, info, "secrets-loading");
  await page.unrouteAll({ behavior: "ignoreErrors" });
  await fakeApi(page, signedIn({ "/v1/secrets": { json: { ...data.secrets(), secrets: [] } } }));
  await page.reload();
  await expect(page.getByTestId("empty")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "secrets-empty");
});

test("when they can't be loaded, says so with a retry", async ({ page }, info) => {
  await fakeApi(page, signedIn({ "/v1/secrets": { status: 503 } }));
  await signIn(page, "asha", "/account/secrets/");
  await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
  await expectAccessible(page);
  await capture(page, info, "secrets-error");
});

test("saves a value once and keeps it nowhere on the page", async ({ page }, info) => {
  let sent: unknown = null;
  await fakeApi(
    page,
    signedIn({
      "/v1/secrets/[^/]+": (_call, request) => {
        sent = request.postDataJSON();
        return { json: data.secrets().secrets[0] };
      },
    }),
  );
  await signIn(page, "asha", "/account/secrets/");
  await form(page).locator('[name="name"]').fill("hf_token");
  await form(page).locator('[name="value"]').fill(VALUE);
  await form(page).locator('button[type="submit"]').click();
  await expect(page.getByTestId("secret-saved")).toContainText(data.secrets().secrets[0]!.name);
  expect(sent).toEqual({ value: VALUE });
  await expect(form(page).locator('[name="value"]')).toHaveValue("");
  await expectAccessible(page);
  await capture(page, info, "secrets-saved");
  const stored = await page.evaluate(() =>
    [localStorage, sessionStorage].map((store) => JSON.stringify(Object.entries(store))).join("\n"),
  );
  expect(stored).not.toContain(VALUE);
});
