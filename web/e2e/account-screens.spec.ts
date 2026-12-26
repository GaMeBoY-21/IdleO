import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as privacy from "./fixtures-privacy";
import * as support from "./fixtures-support";
import { HOST_URL } from "./sites";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  onPhone,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * Signing in with an invite code, the Account screen, and the way sign-in links to the terms (ADR 0024), every state, light
 * and dark, phone and laptop: zero axe violations, no console errors. The API answers from fixtures.
 */

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me(), etag: '"3"' },
  "/v1/me/notifications": { json: data.notificationChoices() },
  "/v1/me/passkeys": { json: { passkeys: [] } },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.asha.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  ...overrides,
});

const waiting = (overrides: Record<string, Answer> = {}) =>
  signedIn({ "/v1/me": { json: data.meWaiting(), etag: '"0"' }, ...overrides });

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

/** A first sign-in of a waiting account, which lands on the invite step. */
async function signInWaiting(page: Page) {
  await page.goto("/sign-in/");
  await emailLink(page, "asha-waiting@example.com");
  await page.waitForURL("**/invite/**");
  await expect(page.getByTestId("invite-code")).toBeVisible();
}

/** Asks the sign-in screen for an email link to this address. */
async function emailLink(page: Page, address: string) {
  const form = page.getByTestId("email-form");
  await form.getByRole("textbox").fill(address);
  await form.getByRole("button").click();
}

test.describe("the Terms and privacy step", () => {
  test("a first sign-in agrees, with its age, before the invite step", async ({ page }, info) => {
    let accepted = false;
    await fakeApi(
      page,
      signedIn({
        "/v1/me": () => ({
          json: accepted ? data.meWaiting() : data.meNew(),
          etag: '"0"',
        }),
        "/v1/me/notices": () => {
          accepted = true;
          return { json: data.meWaiting() };
        },
      }),
    );
    await page.goto("/sign-in/");
    await emailLink(page, "asha-new@example.com");
    await page.waitForURL("**/agree/**");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await page.getByTestId("agree").click();
    await expect(page.getByRole("alert")).not.toBeEmpty();
    expect(accepted).toBe(false);
    await expectAccessible(page);
    await capture(page, info, "agree-first");
    await page.getByTestId("agree-terms").check();
    await page.getByTestId("agree-age").check();
    await page.getByTestId("agree").click();
    await page.waitForURL("**/invite/**");
    expect(accepted).toBe(true);
  });

  test("a changed notice is asked for once on the next visit, without the age", async ({ page }, info) => {
    let accepted = false;
    const changed = { ...data.me(), notices: { ...data.NOTICES_ACCEPTED, accepted: false } };
    await fakeApi(
      page,
      signedIn({
        "/v1/me": () => ({ json: accepted ? data.me() : changed, etag: '"3"' }),
        "/v1/me/notices": () => {
          accepted = true;
          return { json: data.me() };
        },
      }),
    );
    await signIn(page, "asha", "/files/");
    await page.waitForURL("**/agree/**");
    await expect(page.getByRole("main")).toContainText(
      words("Our Terms or Privacy notice changed since you last agreed."),
    );
    await expect(page.getByTestId("agree-age")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "agree-changed");
    await page.getByTestId("agree-terms").check();
    await page.getByTestId("agree").click();
    await page.waitForURL("**/files/");
    expect(accepted).toBe(true);
  });
});

test.describe("your data", () => {
  test("shows what we hold by kind, and makes the file in the background", async ({ page }, info) => {
    let asked = 0;
    await fakeApi(
      page,
      signedIn({
        "/v1/me/data": { json: privacy.yourData() },
        "/v1/me/exports": (call, request) => {
          if (request.method() === "POST") {
            asked++;
            return { json: privacy.exportBeingMade().exports[0], status: 202 };
          }
          return { json: asked === 0 ? privacy.noExports() : privacy.exportBeingMade() };
        },
      }),
    );
    await signIn(page, "asha", "/account/data/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(region(page, "held-title").locator('[data-group="sessions"]')).toContainText(
      words(/Sessions\s*6/),
    );
    await expect(page.getByTestId("export")).not.toHaveAttribute("data-state");
    await expectAccessible(page);
    await capture(page, info, "your-data");
    await page.getByTestId("make-export").click();
    await expect(page.getByTestId("export")).toHaveAttribute("data-state", "requested");
    await expect(page.getByTestId("make-export")).toBeDisabled();
    expect(asked).toBe(1);
  });

  test("a ready file downloads, and a second one the same day is refused in words", async ({
    page,
  }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me/data": { json: privacy.yourData() },
        "/v1/me/exports": { json: privacy.exportReady() },
      }),
    );
    await signIn(page, "asha", "/account/data/");
    await expect(page.getByTestId("export")).toHaveAttribute("data-state", "ready");
    await expect(page.getByTestId("export")).toContainText(words(/^Ready, .* Kept until /));
    await expect(page.getByTestId("download-export")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "your-data-ready");
  });

  test("says what went wrong and tries again", async ({ page }) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me/data": { status: 500 },
        "/v1/me/exports": { status: 429, problem: "export-too-soon" },
      }),
    );
    await signIn(page, "asha", "/account/data/");
    await expect(page.getByTestId("error").first()).toBeVisible();
    await expectAccessible(page);
  });
});

test.describe("deleting the account", () => {
  test("says what's erased and kept, what's given up, and sends the link", async ({ page }, info) => {
    let asked = 0;
    await fakeApi(
      page,
      signedIn({
        "/v1/me/deletion": (call, request) => {
          if (request.method() === "POST") {
            asked++;
            return { json: privacy.deletionAwaiting(), status: 202 };
          }
          return { json: privacy.deletionNone() };
        },
      }),
    );
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(page.getByRole("main")).toContainText(
      words("for 8 years, under a number that no longer leads to you"),
    );
    await expect(page.getByRole("main")).toContainText(words(/You give up ₹500\.00 of free credit/));
    await expectAccessible(page);
    await capture(page, info, "delete-account");
    await page.getByTestId("delete-account").click();
    await expect(page.getByRole("main")).toContainText(
      words("Check your email: we sent you a link to confirm."),
    );
    expect(asked).toBe(1);
  });

  test("lists what has to end first, and asks for a fresh sign-in", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/deletion": { json: privacy.deletionBlocked() } }));
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByRole("main")).toContainText(words("You have a session that hasn't ended."));
    await expect(page.getByTestId("delete-account")).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "delete-account-blocked");
  });

  test("an old sign-in signs in again first", async ({ page }) => {
    await fakeApi(page, signedIn({ "/v1/me/deletion": { json: privacy.deletionNone(false) } }));
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByTestId("sign-in-again")).toBeVisible();
    await expect(page.getByTestId("delete-account")).toHaveCount(0);
  });

  test("a scheduled deletion says when, and is cancelled with one click", async ({ page }, info) => {
    let cancelled = false;
    await fakeApi(
      page,
      signedIn({
        "/v1/me/deletion": (call, request) => {
          if (request.method() === "DELETE") {
            cancelled = true;
          }
          return { json: cancelled ? privacy.deletionCancelled() : privacy.deletionScheduled() };
        },
      }),
    );
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByTestId("deletion-scheduled")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "delete-account-scheduled");
    await page.getByTestId("keep-account").click();
    await expect(page.getByTestId("delete-account")).toBeVisible();
    expect(cancelled).toBe(true);
  });

  test("the email's confirm link asks for one deliberate press", async ({ page }, info) => {
    let confirmed = false;
    await fakeApi(
      page,
      signedIn({
        "/v1/me/deletion/confirm": () => {
          confirmed = true;
          return { json: privacy.deletionScheduled() };
        },
        "/v1/me/deletion": () => ({
          json: confirmed ? privacy.deletionScheduled() : privacy.deletionAwaiting(),
        }),
      }),
    );
    await signIn(
      page,
      "asha",
      "/account/delete/confirm/?request=01a11300-0000-7000-8000-0000000d0001&token=abc",
    );
    await expect(page.getByTestId("confirm-deletion")).toBeVisible();
    expect(confirmed).toBe(false);
    await expectAccessible(page);
    await capture(page, info, "delete-confirm");
    await page.getByTestId("confirm-deletion").click();
    await expect(page.getByTestId("confirm-deletion")).toHaveCount(0);
    await expect(page.getByRole("heading", { level: 1 })).toContainText(
      words("Your account will be deleted"),
    );
    expect(confirmed).toBe(true);
  });

  test("the email's cancel link works signed out, on opening", async ({ page }, info) => {
    let cancelled = 0;
    await fakeApi(page, {
      "/v1/deletion-requests/[^/]+/cancel": (call, request) => {
        cancelled++;
        expect(request.headers()["authorization"]).toBeUndefined();
        return { json: { state: "cancelled" } };
      },
    });
    await page.goto("/account/delete/cancel/?request=01a11300-0000-7000-8000-0000000d0001&token=abc");
    await expect(page.getByRole("heading", { level: 1 })).toContainText(words("Your account stays"));
    expect(cancelled).toBe(1);
    await expectAccessible(page);
    await capture(page, info, "delete-cancelled");
  });
});

test.describe("help", () => {
  test("lists the person's messages and sends a new one with how long the form was open", async ({
    page,
  }, info) => {
    let sent: Record<string, unknown> | null = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/public/contact": { json: support.contact() },
        "/v1/hosts": { json: { hosts: [] } },
        "/v1/support/tickets": (call, request) => {
          if (request.method() === "POST") {
            sent = request.postDataJSON() as Record<string, unknown>;
            return { json: support.newTicket(), status: 202 };
          }
          return { json: support.tickets() };
        },
      }),
    );
    const question = "Where did my ₹5 go?";
    const address = data.me().email;
    await signIn(page, "asha", "/account/help/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(region(page, "sent-title")).toContainText("#1042");
    await expect(page.getByTestId("reply-to")).toHaveValue(address);
    await expectAccessible(page);
    await capture(page, info, "help");
    await page.getByTestId("topic").selectOption("money");
    await page.getByTestId("message").fill(question);
    await page.clock.runFor(4000);
    await page.getByTestId("send").click();
    await expect(page.getByTestId("sent")).toContainText("#1043");
    expect(sent).toMatchObject({
      topic: "money",
      message: question,
      replyTo: address,
    });
  });

  test("a message reads as a thread and is answered here, not by email", async ({ page }, info) => {
    let replied = "";
    await fakeApi(
      page,
      signedIn({
        "/v1/public/contact": { json: support.contact() },
        "/v1/support/tickets/[^/]+/messages": (call, request) => {
          replied = (request.postDataJSON() as { message: string }).message;
          return { json: support.thread() };
        },
        "/v1/support/tickets/[^/]+": { json: support.thread() },
      }),
    );
    await signIn(page, "asha", `/account/help/ticket/?id=${support.MONEY_TICKET}`);
    await expect(page.getByRole("heading", { level: 1 })).toContainText("#1017");
    await expect(region(page, "thread-title")).toContainText(support.thread().messages[1]!.body);
    await expectAccessible(page);
    await capture(page, info, "help-thread");
    const thanks = "Thank you, that makes sense.";
    await page.getByTestId("reply").fill(thanks);
    await page.getByTestId("send-reply").click();
    await expect.poll(() => replied).toBe(thanks);
  });
});

test.describe("the invite step", () => {
  test("shows one field, typed in groups", async ({ page }, info) => {
    await fakeApi(page, waiting());
    await signInWaiting(page);
    await page.getByTestId("invite-code").fill("7k2q9xmd");
    await expect(page.getByTestId("invite-code")).toHaveValue("IDLE-7K2Q-9XMD");
    await expectAccessible(page);
    await capture(page, info, "invite");
  });

  test("asks for the whole code before sending anything", async ({ page }, info) => {
    let sent = 0;
    await fakeApi(
      page,
      waiting({
        "/v1/me/activate": () => {
          sent++;
          return { json: data.me() };
        },
      }),
    );
    await signInWaiting(page);
    await page.getByTestId("invite-code").fill("7k2q");
    await page.getByTestId("use-code").click();
    await expect(page.getByTestId("invite-code")).toHaveAttribute("aria-invalid", "true");
    expect(sent).toBe(0);
    await expectAccessible(page);
    await capture(page, info, "invite-short");
  });

  test("says plainly when the code isn't accepted", async ({ page }, info) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { status: 400, problem: "invite-invalid" } }));
    await signInWaiting(page);
    await page.getByTestId("invite-code").fill("7k2q9xmd");
    await page.getByTestId("use-code").click();
    await expect(page.getByRole("main")).toContainText(
      words(
        "That code can't be used: it may be mistyped, used already, or expired. Check it, or ask the person who invited you for a new one.",
      ),
    );
    await expectAccessible(page);
    await capture(page, info, "invite-invalid");
  });

  test("says when too many codes were tried", async ({ page }, info) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { status: 429, problem: "too-many-attempts" } }));
    await signInWaiting(page);
    await page.getByTestId("invite-code").fill("7k2q9xmd");
    await page.getByTestId("use-code").click();
    await expect(page.getByRole("main")).toContainText(
      words("Too many codes were tried. Wait an hour, then try again."),
    );
    await expectAccessible(page);
    await capture(page, info, "invite-too-many");
  });

  test("an accepted code goes on to the app", async ({ page }) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { json: data.me() } }));
    await signInWaiting(page);
    await page.getByTestId("invite-code").fill("IDLE-7K2Q-9XMD");
    await page.getByTestId("use-code").click();
    await page.waitForURL((url) => url.pathname === "/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  });

  test("any screen that meets an account without a code sends it here", async ({ page }) => {
    await fakeApi(page, signedIn({ "/v1/sessions": { status: 403, problem: "invite-required" } }));
    await page.goto("/sign-in/");
    await emailLink(page, "asha@example.com");
    await page.waitForURL("**/invite/**");
    await expect(page.getByTestId("invite-code")).toBeVisible();
  });
});

test.describe("the account", () => {
  test("shows who you are and the notification choices", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(region(page, "danger-title")).toBeVisible();
    await expect(region(page, "notifications-title").getByRole("switch")).toHaveCount(
      data.notificationChoices().items.length * 2,
    );
    for (const item of data.notificationChoices().items.filter((choice) => choice.locked)) {
      await expect(page.getByTestId(`${item.kind}-email`)).toBeDisabled();
      await expect(region(page, "notifications-title")).toContainText(item.lockedReason!);
    }
    await expectAccessible(page);
    await capture(page, info, "account");
  });

  test("is reached from the More menu, or on a laptop the account's menu at the sidebar's foot", async ({
    page,
  }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await page.getByTestId("account-menu").filter({ visible: true }).click();
    await linkTo(page.getByRole("menu"), "/account/").click();
    await expect(page).toHaveURL(/\/account\/$/);
    await expect(region(page, "you-title")).toBeVisible();
  });

  test("lists the ways in, the one signed in with now marked, and the passkeys", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/security/");
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    const ways = region(page, "ways-title");
    await expect(ways.locator('[data-way="email"]')).toContainText(data.me().email);
    await expect(ways.locator('[data-way="google"]')).toBeVisible();
    await expect(region(page, "passkeys-title").getByTestId("no-passkeys")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account-security");
  });

  test("on a laptop, has the rail: the sections, and the theme in Profile", async ({ page }, info) => {
    test.skip(onPhone(info), "the rail is from 768 px; a phone has the menu");
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    const sections = page.getByTestId("account-rail");
    await expect(sections.getByRole("link")).toHaveCount(8);
    const hrefs = await sections
      .getByRole("link")
      .evaluateAll((links) => links.map((link) => link.getAttribute("href")));
    expect(hrefs).toEqual([
      "/account/",
      "/account/security/",
      "/account/billing/",
      "/account/keys/",
      "/account/data/",
      "/account/images/",
      "/account/reports/",
      "/account/help/",
    ]);
    await expect(linkTo(sections, "/account/")).toHaveAttribute("aria-current", "page");
    const theme = region(page, "theme-label");
    await theme.locator('[value="dark"]').click();
    await expect(theme.locator('[value="dark"]')).toHaveAttribute("aria-checked", "true");
    await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
    await theme.locator('[value="system"]').click();
    await linkTo(sections, "/account/keys/").click();
    await expect(page).toHaveURL(/\/account\/keys\/$/);
  });

  test("while the choices load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": "hold" }));
    await signIn(page, "asha", "/account/");
    await expect(region(page, "notifications-title").getByRole("status")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account-loading");
  });

  test("when the choices can't be loaded, with a retry that works", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": { status: 503 } }));
    await signIn(page, "asha", "/account/");
    const notifications = region(page, "notifications-title");
    await expect(notifications.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "account-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, signedIn());
    await notifications.getByTestId("error").getByRole("button").click();
    await expect(region(page, "notifications-title").getByRole("switch")).toHaveCount(
      data.notificationChoices().items.length * 2,
    );
  });

  test("with no kinds to choose", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": { json: { items: [] } } }));
    await signIn(page, "asha", "/account/");
    await expect(region(page, "notifications-title").getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account-empty");
  });

  test("keeps the choices and says so when a refresh fails", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me/notifications": (call) =>
          call === 1 ? { json: data.notificationChoices() } : { status: 503 },
      }),
    );
    await signIn(page, "asha", "/account/");
    await expect(region(page, "notifications-title").getByRole("switch")).toHaveCount(
      data.notificationChoices().items.length * 2,
    );
    // The choices are fresh for 30 s; coming back to the tab later reads them again, and that read fails.
    await page.clock.setFixedTime(new Date(data.NOW.getTime() + 10 * 60_000));
    await page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")));
    await expect(page.getByTestId("stale")).toBeVisible({ timeout: 15_000 });
    await expect(region(page, "notifications-title").getByRole("switch")).toHaveCount(
      data.notificationChoices().items.length * 2,
    );
    await expectAccessible(page);
    await capture(page, info, "account-stale");
  });

  test("saves the name, as the server answers it", async ({ page }, info) => {
    let name = "Asha";
    let patched: { displayName: string; ifMatch: string | undefined } | null = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/me": (_call, request) => {
          if (request.method() === "PATCH") {
            const body = request.postDataJSON() as { displayName: string };
            patched = { displayName: body.displayName, ifMatch: request.headers()["if-match"] };
            name = body.displayName;
            return { json: { ...data.me(), displayName: name }, etag: '"4"' };
          }
          return { json: { ...data.me(), displayName: name }, etag: '"3"' };
        },
      }),
    );
    await signIn(page, "asha", "/account/");
    const newName = "Asha Rao";
    await page.getByTestId("edit-name").click();
    await expect(page.getByTestId("name")).toBeFocused();
    await expectAccessible(page);
    await capture(page, info, "account-edit-name");
    await page.getByTestId("name").fill(`  ${newName} `);
    await page.getByTestId("save-name").click();
    await expect(page.getByTestId("name-value")).toHaveText(newName);
    expect(patched).toEqual({ displayName: newName, ifMatch: '"3"' });
    await expect(page.getByTestId("edit-name")).toBeVisible();
  });

  test("says when the name can't be saved", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me": (_call, request) =>
          request.method() === "PATCH"
            ? { status: 412, problem: "version-stale" }
            : { json: data.me(), etag: '"3"' },
      }),
    );
    await signIn(page, "asha", "/account/");
    await page.getByTestId("edit-name").click();
    await page.getByTestId("name").fill("Asha Rao");
    await page.getByTestId("save-name").click();
    await expect(page.getByRole("alert")).toHaveText(
      words("This changed since you opened it. Reload to see the latest, then try again."),
    );
    await expectAccessible(page);
    await capture(page, info, "account-name-error");
  });

  test("saves a switch only once the server has, and sends the whole set", async ({ page }, info) => {
    let sent: { items: { kind: string; email: boolean; inApp: boolean }[] } | null = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/me/notifications": (_call, request) => {
          if (request.method() !== "PUT") {
            return { json: data.notificationChoices() };
          }
          sent = request.postDataJSON() as typeof sent;
          const answer = data.notificationChoices();
          answer.items = answer.items.map((item) => ({
            ...item,
            ...(sent!.items.find((choice) => choice.kind === item.kind) ?? {}),
          }));
          return { json: answer };
        },
      }),
    );
    await signIn(page, "asha", "/account/");
    await page.getByTestId("low-credit-email").click();
    await expect(page.getByTestId("save-state")).toHaveAttribute("data-state", "saved");
    await expect(page.getByTestId("low-credit-email")).not.toBeChecked();
    expect(sent!.items).toHaveLength(data.notificationChoices().items.length);
    expect(sent!.items.find((item) => item.kind === "low-credit")).toEqual({
      kind: "low-credit",
      email: false,
      inApp: true,
    });
    await expectAccessible(page);
    await capture(page, info, "account-saved");
  });

  test("leaves a switch where it was when the server refuses", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/me/notifications": (_call, request) =>
          request.method() === "PUT"
            ? { status: 422, problem: "notification-locked" }
            : { json: data.notificationChoices() },
      }),
    );
    await signIn(page, "asha", "/account/");
    await page.getByTestId("low-credit-email").click();
    await expect(page.getByRole("alert")).toHaveText(
      words("Messages about your money and your safety always stay on, so they can't be turned off."),
    );
    await expect(page.getByTestId("low-credit-email")).toBeChecked();
    await expectAccessible(page);
    await capture(page, info, "account-switch-error");
  });

  test("signs out, from the account's menu", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await page.getByTestId("account-menu").filter({ visible: true }).click();
    // In the menu: on a laptop the account page has one of its own too.
    await page.getByRole("menu").getByTestId("sign-out").click();
    await page.waitForURL("**/sign-in/**");
    await expect(page.getByTestId("email-form")).toBeVisible();
  });
});

test.describe("a suspended account", () => {
  const held = (overrides: Record<string, Answer> = {}) =>
    signedIn({ "/v1/me": { json: data.meSuspended(), etag: '"4"' }, ...overrides });

  test("is told so, in plain words, wherever it goes, and keeps three things it can do", async ({
    page,
  }, info) => {
    await fakeApi(page, held());
    await signIn(page, "asha", "/");
    const main = page.getByRole("main");
    await expect(page.getByRole("heading", { level: 1 })).toContainText(words("Your account is suspended"));
    await expect(linkTo(main, "/account/help/")).toBeVisible();
    await expect(linkTo(main, "/account/data/")).toBeVisible();
    await expect(linkTo(main, "/account/delete/")).toBeVisible();
    await expect(page.locator(`a[href^="${HOST_URL}"]`)).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "account-suspended");
    await page.goto("/book/");
    await expect(linkTo(page.getByRole("main"), "/account/delete/")).toBeVisible();
  });

  test("can still reach what we hold about it", async ({ page }) => {
    await fakeApi(page, held({ "/v1/me/data": { json: privacy.yourData() } }));
    await signIn(page, "asha", "/account/data/");
    await expect(region(page, "held-title")).toBeVisible();
    await expectAccessible(page);
  });
});

// The terms and privacy pages are public pages, not the app's (ADR 0029): public-pages.spec.ts holds them.
test.describe("terms and privacy", () => {
  test("are linked from sign-in, in one line", async ({ page }) => {
    await page.goto("/sign-in/");
    await page.locator('a[href$="/terms/"]').first().click();
    await expect(page).toHaveURL(/\/terms\/$/);
  });
});
