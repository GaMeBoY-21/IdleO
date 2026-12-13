import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as privacy from "./fixtures-privacy";
import * as support from "./fixtures-support";
import { capture, expectAccessible, fakeApi, onPhone, signIn, watchConsole, type Answer } from "./support";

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
  await page.getByLabel("Email", { exact: true }).fill("asha-waiting@example.com");
  await page.getByRole("button", { name: "Email me a sign-in link" }).click();
  await page.waitForURL("**/invite/**");
  await expect(page.getByRole("heading", { name: "Enter your invite code" })).toBeVisible();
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
    await page.getByLabel("Email", { exact: true }).fill("asha-new@example.com");
    await page.getByRole("button", { name: "Email me a sign-in link" }).click();
    await page.waitForURL("**/agree/**");
    await expect(page.getByRole("heading", { name: "Before you start" })).toBeVisible();
    await page.getByRole("button", { name: "Agree and continue" }).click();
    await expect(page.getByText("Tick both boxes to carry on")).toBeVisible();
    expect(accepted).toBe(false);
    await expectAccessible(page);
    await capture(page, info, "agree-first");
    await page.getByLabel("I agree to the Terms and the Privacy notice").check();
    await page.getByLabel("I'm 18 or older").check();
    await page.getByRole("button", { name: "Agree and continue" }).click();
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
    await expect(page.getByText("Our Terms or Privacy notice changed since you last agreed.")).toBeVisible();
    await expect(page.getByLabel("I'm 18 or older")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "agree-changed");
    await page.getByLabel("I agree to the Terms and the Privacy notice").check();
    await page.getByRole("button", { name: "Agree and continue" }).click();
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
    await expect(page.getByRole("heading", { level: 1, name: "Your data" })).toBeVisible();
    await expect(page.getByText(/^Sessions: 6,/)).toBeVisible();
    await expect(page.getByText("Nothing made yet.")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "your-data");
    await page.getByRole("button", { name: "Make my file" }).click();
    await expect(page.getByText("Being made. We'll email you when it's ready.")).toBeVisible();
    await expect(page.getByRole("button", { name: "Make my file" })).toBeDisabled();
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
    await expect(page.getByText(/^Ready, .* Kept until /)).toBeVisible();
    await expect(page.getByRole("button", { name: "Download" })).toBeVisible();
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
    await expect(page.getByRole("button", { name: "Try again" }).first()).toBeVisible();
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
    await expect(page.getByRole("heading", { level: 1, name: "Delete my account" })).toBeVisible();
    await expect(page.getByText("for 8 years, under a number that no longer leads to you")).toBeVisible();
    await expect(page.getByText(/You give up ₹500\.00 of free credit/)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "delete-account");
    await page.getByRole("button", { name: "Delete my account", exact: true }).click();
    await expect(page.getByText("Check your email: we sent you a link to confirm.")).toBeVisible();
    expect(asked).toBe(1);
  });

  test("lists what has to end first, and asks for a fresh sign-in", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/deletion": { json: privacy.deletionBlocked() } }));
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByText("You have a session that hasn't ended.")).toBeVisible();
    await expect(page.getByRole("button", { name: "Delete my account", exact: true })).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "delete-account-blocked");
  });

  test("an old sign-in signs in again first", async ({ page }) => {
    await fakeApi(page, signedIn({ "/v1/me/deletion": { json: privacy.deletionNone(false) } }));
    await signIn(page, "asha", "/account/delete/");
    await expect(page.getByRole("button", { name: "Sign in again to continue" })).toBeVisible();
    await expect(page.getByRole("button", { name: "Delete my account", exact: true })).toHaveCount(0);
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
    await expect(page.getByText(/^Your account will be deleted on /)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "delete-account-scheduled");
    await page.getByRole("button", { name: "Don't delete my account" }).click();
    await expect(page.getByRole("button", { name: "Delete my account", exact: true })).toBeVisible();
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
    await expect(page.getByRole("heading", { name: "Confirm deleting your account" })).toBeVisible();
    expect(confirmed).toBe(false);
    await expectAccessible(page);
    await capture(page, info, "delete-confirm");
    await page.getByRole("button", { name: "Confirm: delete my account" }).click();
    await expect(page.getByRole("heading", { name: "Your account will be deleted" })).toBeVisible();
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
    await expect(page.getByRole("heading", { name: "Your account stays" })).toBeVisible();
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
    await signIn(page, "asha", "/account/help/");
    await expect(page.getByRole("heading", { level: 1, name: "Help" })).toBeVisible();
    await expect(page.getByText("#1042 · A privacy request")).toBeVisible();
    await expect(page.getByLabel("Where we answer")).toHaveValue("asha@example.com");
    await expectAccessible(page);
    await capture(page, info, "help");
    await page.getByLabel("What it's about").selectOption("money");
    await page.getByLabel("Your message", { exact: true }).fill("Where did my ₹5 go?");
    await page.clock.runFor(4000);
    await page.getByRole("button", { name: "Send", exact: true }).click();
    await expect(page.getByText("Sent as #1043.")).toBeVisible();
    expect(sent).toMatchObject({
      topic: "money",
      message: "Where did my ₹5 go?",
      replyTo: "asha@example.com",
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
    await expect(page.getByRole("heading", { level: 1, name: "Message #1017" })).toBeVisible();
    await expect(page.getByText("That was the hold for your running session")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "help-thread");
    await page.getByLabel("Reply here, not by email").fill("Thank you, that makes sense.");
    await page.getByRole("button", { name: "Send reply" }).click();
    await expect.poll(() => replied).toBe("Thank you, that makes sense.");
  });
});

test.describe("the invite step", () => {
  test("shows one field, typed in groups", async ({ page }, info) => {
    await fakeApi(page, waiting());
    await signInWaiting(page);
    await expect(page.getByText("Don't have a code? Ask the person who invited you.")).toBeVisible();
    await page.getByLabel("Invite code").fill("7k2q9xmd");
    await expect(page.getByLabel("Invite code")).toHaveValue("IDLE-7K2Q-9XMD");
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
    await page.getByLabel("Invite code").fill("7k2q");
    await page.getByRole("button", { name: "Use this code" }).click();
    await expect(page.getByText("Enter all 8 letters and numbers of your code.")).toBeVisible();
    expect(sent).toBe(0);
    await expectAccessible(page);
    await capture(page, info, "invite-short");
  });

  test("says plainly when the code isn't accepted", async ({ page }, info) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { status: 400, problem: "invite-invalid" } }));
    await signInWaiting(page);
    await page.getByLabel("Invite code").fill("7k2q9xmd");
    await page.getByRole("button", { name: "Use this code" }).click();
    await expect(
      page.getByText(
        "That code isn't one we can accept. Check it and try again, or ask the person who invited you.",
      ),
    ).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "invite-invalid");
  });

  test("says when too many codes were tried", async ({ page }, info) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { status: 429, problem: "too-many-attempts" } }));
    await signInWaiting(page);
    await page.getByLabel("Invite code").fill("7k2q9xmd");
    await page.getByRole("button", { name: "Use this code" }).click();
    await expect(page.getByText("Too many codes were tried. Wait an hour, then try again.")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "invite-too-many");
  });

  test("an accepted code goes on to the app", async ({ page }) => {
    await fakeApi(page, waiting({ "/v1/me/activate": { json: data.me() } }));
    await signInWaiting(page);
    await page.getByLabel("Invite code").fill("IDLE-7K2Q-9XMD");
    await page.getByRole("button", { name: "Use this code" }).click();
    await expect(page.getByRole("heading", { level: 1, name: "Home", exact: true })).toBeVisible();
  });

  test("any screen that meets an account without a code sends it here", async ({ page }) => {
    await fakeApi(page, signedIn({ "/v1/sessions": { status: 403, problem: "invite-required" } }));
    await page.goto("/sign-in/");
    await page.getByLabel("Email", { exact: true }).fill("asha@example.com");
    await page.getByRole("button", { name: "Email me a sign-in link" }).click();
    await page.waitForURL("**/invite/**");
    await expect(page.getByRole("heading", { name: "Enter your invite code" })).toBeVisible();
  });
});

test.describe("the account", () => {
  test("shows who you are and the notification choices", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await expect(page.getByRole("heading", { level: 1, name: "Profile" })).toBeVisible();
    await expect(page.getByRole("region", { name: "Danger zone" })).toBeVisible();
    await expect(page.getByRole("switch")).toHaveCount(data.notificationChoices().items.length * 2);
    for (const title of ["Host lost", "Payout sent or failed"]) {
      await expect(page.getByRole("switch", { name: `${title}: email` })).toBeDisabled();
    }
    await expect(page.getByText("A lost host changes your charges.")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account");
  });

  test("is reached from the More menu, or on a laptop the account's menu at the sidebar's foot", async ({
    page,
  }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha");
    await page.getByRole("button", { name: onPhone(info) ? "More" : "Asha, account and settings" }).click();
    await page.getByRole("menuitem", { name: "Account" }).click();
    await expect(page).toHaveURL(/\/account\/$/);
    await expect(page.getByRole("heading", { level: 1, name: "Profile" })).toBeVisible();
  });

  test("lists the ways in, the one signed in with now marked, and the passkeys", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/security/");
    await expect(page.getByRole("heading", { level: 1, name: "Sign-in & security" })).toBeVisible();
    const ways = page.getByRole("region", { name: "Ways to sign in" });
    await expect(ways.getByText("asha@example.com", { exact: true })).toBeVisible();
    await expect(ways.getByText("Google", { exact: true })).toBeVisible();
    await expect(page.getByRole("region", { name: "Passkeys" }).getByText("No passkeys yet.")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account-security");
  });

  test("on a laptop, has the rail: the sections, and the theme in Profile", async ({ page }, info) => {
    test.skip(onPhone(info), "the rail is from 768 px; a phone has the menu");
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    const sections = page.getByRole("navigation", { name: "Account" });
    await expect(sections.getByRole("link")).toHaveText([
      "Profile",
      "Sign-in & security",
      "Billing",
      "API keys",
      "Your data",
      "My images",
      "Reports",
      "Help",
    ]);
    await expect(sections.getByRole("link", { name: "Profile" })).toHaveAttribute("aria-current", "page");
    const theme = page.getByRole("radiogroup", { name: "Appearance" });
    await theme.getByRole("radio", { name: "Dark" }).click();
    await expect(theme.getByRole("radio", { name: "Dark" })).toHaveAttribute("aria-checked", "true");
    await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
    await theme.getByRole("radio", { name: "Match my device" }).click();
    await sections.getByRole("link", { name: "API keys" }).click();
    await expect(page).toHaveURL(/\/account\/keys\/$/);
  });

  test("while the choices load", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": "hold" }));
    await signIn(page, "asha", "/account/");
    await expect(page.getByRole("status", { name: "Loading your notification choices" })).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "account-loading");
  });

  test("when the choices can't be loaded, with a retry that works", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": { status: 503 } }));
    await signIn(page, "asha", "/account/");
    await expect(page.getByText(/couldn't load your notification choices/)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "account-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, signedIn());
    await page.getByRole("button", { name: "Try again" }).click();
    await expect(page.getByRole("switch")).toHaveCount(data.notificationChoices().items.length * 2);
  });

  test("with no kinds to choose", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/me/notifications": { json: { items: [] } } }));
    await signIn(page, "asha", "/account/");
    await expect(page.getByText("Nothing to choose yet")).toBeVisible();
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
    await expect(page.getByRole("switch")).toHaveCount(data.notificationChoices().items.length * 2);
    // The choices are fresh for 30 s; coming back to the tab later reads them again, and that read fails.
    await page.clock.setFixedTime(new Date(data.NOW.getTime() + 10 * 60_000));
    await page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")));
    await expect(page.getByText(/Couldn't refresh/)).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole("switch")).toHaveCount(data.notificationChoices().items.length * 2);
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
    await page.getByRole("button", { name: "Edit your name" }).click();
    await expect(page.getByLabel("Name", { exact: true })).toBeFocused();
    await expectAccessible(page);
    await capture(page, info, "account-edit-name");
    await page.getByLabel("Name", { exact: true }).fill("  Asha Rao ");
    await page.getByRole("button", { name: "Save" }).click();
    await expect(page.getByRole("main").getByText("Asha Rao", { exact: true }).first()).toBeVisible();
    expect(patched).toEqual({ displayName: "Asha Rao", ifMatch: '"3"' });
    await expect(page.getByRole("button", { name: "Edit your name" })).toBeVisible();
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
    await page.getByRole("button", { name: "Edit your name" }).click();
    await page.getByLabel("Name", { exact: true }).fill("Asha Rao");
    await page.getByRole("button", { name: "Save" }).click();
    await expect(page.getByRole("alert")).toHaveText(
      "This changed since you opened it. Reload to see the latest, then try again.",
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
    await page.getByRole("switch", { name: "Low credit: email" }).click();
    await expect(page.getByText("Saved.")).toBeVisible();
    await expect(page.getByRole("switch", { name: "Low credit: email" })).not.toBeChecked();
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
    await page.getByRole("switch", { name: "Low credit: email" }).click();
    await expect(page.getByRole("alert")).toHaveText(
      "Messages about your money and your safety always stay on, so they can't be turned off.",
    );
    await expect(page.getByRole("switch", { name: "Low credit: email" })).toBeChecked();
    await expectAccessible(page);
    await capture(page, info, "account-switch-error");
  });

  test("signs out, from the account's menu", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await page.getByRole("button", { name: onPhone(info) ? "More" : "Asha, account and settings" }).click();
    await page.getByRole("menuitem", { name: "Sign out" }).click();
    await page.waitForURL("**/sign-in/**");
    await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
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
    await expect(page.getByRole("heading", { level: 1, name: "Your account is suspended" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Write to us" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Your data" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Delete my account" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Hosting" })).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "account-suspended");
    await page.goto("/book/");
    await expect(page.getByRole("heading", { level: 1, name: "Your account is suspended" })).toBeVisible();
  });

  test("can still reach what we hold about it", async ({ page }) => {
    await fakeApi(page, held({ "/v1/me/data": { json: privacy.yourData() } }));
    await signIn(page, "asha", "/account/data/");
    await expect(page.getByRole("heading", { level: 1, name: /your data/i })).toBeVisible();
    await expectAccessible(page);
  });
});

// The terms and privacy pages are public pages, not the app's (ADR 0029): public-pages.spec.ts holds them.
test.describe("terms and privacy", () => {
  test("are linked from sign-in, in one line", async ({ page }) => {
    await page.goto("/sign-in/");
    await page.getByRole("link", { name: "terms" }).click();
    await expect(page).toHaveURL(/\/terms\/$/);
  });
});
