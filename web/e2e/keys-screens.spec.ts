import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * Account → API keys and the page that approves a CLI sign-in (ADR 0025), every state, light and dark, phone and
 * laptop: zero axe violations, no console errors. The API answers from fixtures.
 */

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me(), etag: '"3"' },
  "/v1/me/notifications": { json: data.notificationChoices() },
  "/v1/api-keys": { json: data.apiKeys() },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.asha.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  ...overrides,
});

const cli = data.apiKeys().keys[0]!;
const dashboard = data.apiKeys().keys[1]!;
/** What the test names its own new key. */
const NEW = "CI box";
const keys = (page: Page) => region(page, "keys-title");
const create = (page: Page) => page.getByRole("form");
const keyRow = (page: Page, name: string) => keys(page).getByRole("row").filter({ hasText: name });

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

test.describe("API keys", () => {
  test("lists each key by its name, first characters and scope, never the key", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/keys/");
    const items = keys(page).locator("tbody").getByRole("row");
    await expect(items).toHaveCount(2);
    await expect(items.first()).toContainText(cli.name);
    await expect(items.first()).toContainText(`${cli.prefix}…`);
    await expect(items.first()).toContainText(words("Full access"));
    await expect(items.first()).toContainText(words("12 min ago"));
    await expect(items.nth(1)).toContainText(words("Read only"));
    await expect(items.nth(1)).toContainText(words("never used"));
    await expectAccessible(page);
    await capture(page, info, "keys");
  });

  test("is reached from Account", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await linkTo(page, "/account/keys/").filter({ visible: true }).first().click();
    await expect(page).toHaveURL(/\/account\/keys\/$/);
    await expect(keys(page)).toBeVisible();
  });

  test("while the keys load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/api-keys": "hold" }));
    await signIn(page, "asha", "/account/keys/");
    await expect(keys(page).getByRole("status")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "keys-loading");
  });

  test("when the keys can't be loaded, with a retry that works", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/api-keys": { status: 503 } }));
    await signIn(page, "asha", "/account/keys/");
    await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "keys-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, signedIn());
    await page.getByTestId("error").getByRole("button").click();
    await expect(page.getByText(cli.name)).toBeVisible();
  });

  test("with no keys yet", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/api-keys": { json: { keys: [] } } }));
    await signIn(page, "asha", "/account/keys/");
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "keys-empty");
  });

  test("keeps the keys and says so when a refresh fails", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({ "/v1/api-keys": (call) => (call === 1 ? { json: data.apiKeys() } : { status: 503 }) }),
    );
    await signIn(page, "asha", "/account/keys/");
    await expect(page.getByText(cli.name)).toBeVisible();
    await page.clock.setFixedTime(new Date(data.NOW.getTime() + 10 * 60_000));
    await page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")));
    await expect(page.getByTestId("stale")).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText(cli.name)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "keys-stale");
  });

  test("makes a key, shows it once with a warning, and lists it", async ({ page, context }, info) => {
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    let made = false;
    let sent: { name: string; scope: string; key: string | undefined } | null = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/api-keys": (_call, request) => {
          if (request.method() === "POST") {
            const body = request.postDataJSON() as { name: string; scope: string };
            sent = { ...body, key: request.headers()["idempotency-key"] };
            made = true;
            return { json: data.newApiKey(body.name, "read"), status: 201 };
          }
          const list = data.apiKeys();
          return {
            json: made
              ? {
                  keys: [{ ...data.newApiKey(NEW, "read"), key: undefined, createdVia: "web" }, ...list.keys],
                }
              : list,
          };
        },
      }),
    );
    await signIn(page, "asha", "/account/keys/");
    await create(page).locator('[name="name"]').fill(`  ${NEW} `);
    await create(page).locator('[name="scope"][value="read"]').check();
    await expectAccessible(page);
    await capture(page, info, "keys-create");
    await create(page).locator('button[type="submit"]').click();

    await expect(page.getByTestId("new-key")).toHaveText(data.newApiKey(NEW, "read").key);
    // The warning that it's shown once: the words are the point.
    await expect(page.getByText(words("Copy it now. You won't see it again."))).toBeVisible();
    expect(sent).toMatchObject({ name: NEW, scope: "read" });
    expect(sent!.key).toMatch(/^[0-9a-f-]{36}$/);
    await expectAccessible(page);
    await capture(page, info, "keys-created");
    const copy = page
      .getByRole("region")
      .filter({ has: page.getByTestId("new-key") })
      .getByRole("button")
      .first();
    await copy.click();
    await expect(copy).toHaveAttribute("data-state", "copied");
    expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(data.newApiKey(NEW, "read").key);

    await page.getByTestId("done").click();
    await expect(page.getByTestId("new-key")).toHaveCount(0);
    await expect(page.getByText(data.newApiKey(NEW, "read").key)).toHaveCount(0);
    await expect(page.getByText(NEW, { exact: true })).toBeVisible();
  });

  test("never keeps the key after the page is left", async ({ page }) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/api-keys": (_call, request) =>
          request.method() === "POST"
            ? { json: data.newApiKey(NEW, "full"), status: 201 }
            : { json: data.apiKeys() },
      }),
    );
    await signIn(page, "asha", "/account/keys/");
    await create(page).locator('[name="name"]').fill(NEW);
    await create(page).locator('button[type="submit"]').click();
    await expect(page.getByTestId("new-key")).toBeVisible();
    await page.goto("/account/keys/");
    await expect(page.getByTestId("new-key")).toHaveCount(0);
    const stored = await page.evaluate(() =>
      [localStorage, sessionStorage].map((store) =>
        Object.keys(store)
          .map((name) => `${name}=${store.getItem(name) ?? ""}`)
          .join("\n"),
      ),
    );
    expect(stored.join("\n")).not.toContain("idleo_z5w2n9ca");
  });

  test("says when a key can't be made", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/api-keys": (_call, request) =>
          request.method() === "POST"
            ? { status: 409, problem: "too-many-api-keys" }
            : { json: data.apiKeys() },
      }),
    );
    await signIn(page, "asha", "/account/keys/");
    await create(page).locator('[name="name"]').fill("one too many");
    await create(page).locator('button[type="submit"]').click();
    // What to do about it, in the problem's own words.
    await expect(page.getByRole("alert")).toHaveText(
      words("You have 20 API keys. Revoke one you no longer use, then create this one."),
    );
    await expectAccessible(page);
    await capture(page, info, "keys-too-many");
  });

  test("asks for a name before making a key", async ({ page }) => {
    let posts = 0;
    await fakeApi(
      page,
      signedIn({
        "/v1/api-keys": (_call, request) => {
          if (request.method() === "POST") {
            posts++;
          }
          return { json: data.apiKeys() };
        },
      }),
    );
    await signIn(page, "asha", "/account/keys/");
    await create(page).locator('button[type="submit"]').click();
    await expect(create(page).locator('[name="name"]')).toHaveAttribute("aria-invalid", "true");
    expect(posts).toBe(0);
  });

  test("asks before revoking, then the key is gone", async ({ page }, info) => {
    let revoked = false;
    await fakeApi(
      page,
      signedIn({
        "/v1/api-keys/[^/]+": (_call, request) => {
          if (request.method() === "DELETE") {
            revoked = true;
            return { json: {}, status: 204 };
          }
          return { status: 404 };
        },
        "/v1/api-keys": () => ({
          json: revoked ? { keys: data.apiKeys().keys.slice(0, 1) } : data.apiKeys(),
        }),
      }),
    );
    await signIn(page, "asha", "/account/keys/");
    await keyRow(page, dashboard.name).getByRole("button").click();
    await expect(page.getByRole("dialog")).toContainText(dashboard.name);
    await expectAccessible(page);
    await capture(page, info, "keys-revoke");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByRole("dialog")).toHaveCount(0);
    await expect(page.getByText(dashboard.name, { exact: true })).toHaveCount(0);
    await expect(page.getByText(cli.name)).toBeVisible();
  });

  test("keeping a key leaves it in the list", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/keys/");
    await keyRow(page, dashboard.name).getByRole("button").click();
    await page.getByRole("dialog").getByTestId("keep").click();
    await expect(page.getByRole("dialog")).toHaveCount(0);
    await expect(page.getByText(dashboard.name, { exact: true })).toBeVisible();
  });
});

test.describe("approving a CLI sign-in", () => {
  const CODE = "WDJB-MJHT";
  const login = (overrides: Record<string, Answer> = {}) =>
    signedIn({ "/v1/cli-logins": { json: data.pendingCliLogin() }, ...overrides });

  test("shows the device and the code to compare, and approves", async ({ page }, info) => {
    let approved = false;
    await fakeApi(
      page,
      login({
        "/v1/cli-logins/[^/]+/approve": () => {
          approved = true;
          return { json: data.pendingCliLogin() };
        },
      }),
    );
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    await expect(page.getByTestId("device")).toContainText(data.pendingCliLogin().deviceName);
    await expect(page.getByTestId("code")).toHaveText(CODE);
    await expectAccessible(page);
    await capture(page, info, "cli-login");
    await page.getByTestId("approve").click();
    await expect(page.getByTestId("approved")).toBeVisible();
    expect(approved).toBe(true);
    await expectAccessible(page);
    await capture(page, info, "cli-login-approved");
  });

  test("Cancel approves nothing", async ({ page }, info) => {
    let approved = false;
    await fakeApi(
      page,
      login({
        "/v1/cli-logins/[^/]+/approve": () => {
          approved = true;
          return { json: data.pendingCliLogin() };
        },
      }),
    );
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    await page.getByTestId("cancel").click();
    await expect(page.getByTestId("not-approved")).toBeVisible();
    expect(approved).toBe(false);
    await expectAccessible(page);
    await capture(page, info, "cli-login-cancelled");
  });

  test("while it's looked up", async ({ page }, info) => {
    await fakeApi(page, login({ "/v1/cli-logins": "hold" }));
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    await expect(page.getByRole("status")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "cli-login-loading");
  });

  test("a sign-in that has expired or was used says so and what to do", async ({ page }, info) => {
    await fakeApi(page, login({ "/v1/cli-logins": { status: 404, problem: "not-found" } }));
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    // What to do next, in words: the point of this screen.
    await expect(page.getByTestId("ended")).toContainText(words("Run idleo login again"));
    await expectAccessible(page);
    await capture(page, info, "cli-login-ended");
  });

  test("an error that isn't the code's, with a retry", async ({ page }, info) => {
    await fakeApi(page, login({ "/v1/cli-logins": { status: 503 } }));
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expect(page.locator("main").getByRole("button")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "cli-login-error");
  });

  test("an approval that fails can be tried again; one that came too late has ended", async ({
    page,
  }, info) => {
    let late = false;
    await fakeApi(
      page,
      login({
        "/v1/cli-logins/[^/]+/approve": () =>
          late ? { status: 400, problem: "cli-login-expired" } : { status: 503 },
      }),
    );
    await signIn(page, "asha", `/cli-login/?code=${CODE}`);
    await page.getByTestId("approve").click();
    await expect(page.getByRole("alert")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "cli-login-refused");
    late = true;
    await page.getByTestId("approve").click();
    await expect(page.getByTestId("ended")).toContainText(words("Run idleo login again"));
    await expect(page.getByTestId("approve")).toHaveCount(0);
  });

  test("without a code, says how to get one", async ({ page }) => {
    await fakeApi(page, login());
    await signIn(page, "asha", "/cli-login/");
    await expect(page.getByTestId("no-code")).toContainText(words("idleo login"));
  });
});
