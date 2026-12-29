import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as admin from "./fixtures-admin";
import * as images from "./fixtures-images";
import { routes } from "./fixtures-admin-routes";
import * as support from "./fixtures-support";
import * as trust from "./fixtures-trust";
import {
  capture,
  codesShown,
  expectAccessible,
  fakeApi,
  linkTo,
  signIn,
  adminTable,
  type Answer,
  typeToConfirm,
  watchConsole,
  words,
} from "./support";
import { ADMIN_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * The admin console (ADR 0027), every screen and its states, light and dark, phone and laptop: zero axe violations,
 * no console errors. The API answers from fixtures; the journeys against the real stack are admin-journey.spec.ts.
 */

/** A search form's button: every list's filters are one `role="search"` form. */
const searchButton = (page: Page) => page.getByRole("search").locator('button[type="submit"]');

async function open(page: Page, path: string, overrides: Record<string, Answer> = {}) {
  await fakeApi(page, routes(overrides));
  await signIn(page, "asha", path);
}

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(async ({ page }) => {
  finish();
  if (new URL(page.url()).pathname.startsWith("/admin/")) {
    expect(await codesShown(page), "codes shown without words").toEqual([]);
  }
});

test.describe("the way in", () => {
  test("is a page that isn't there for anyone who isn't an admin", async ({ page }, info) => {
    await open(page, "/admin/", { "/admin/v1/session": { status: 404 } });
    await expect(page.getByTestId("not-found")).toBeVisible();
    // Nothing says there's a console here.
    await expect(page.getByText(words("Admin"))).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "admin-not-found");
  });

  test("sets up the authenticator once, with a QR code, then shows the recovery codes once", async ({
    page,
  }, info) => {
    let set = false;
    await open(page, "/admin/", {
      "/admin/v1/session": () => ({ json: set ? admin.inside : admin.notEnrolled }),
      "/admin/v1/second-factor": { json: admin.enrolment, status: 201 },
      "/admin/v1/second-factor/confirm": (_call, request) => {
        expect(request.postDataJSON()).toEqual({ totp: "287082" });
        set = true;
        return { json: admin.confirmed };
      },
    });
    await expect(page.locator('main[data-step="enrol"]')).toBeVisible();
    await expect(page.getByRole("main").getByRole("img")).toBeVisible();
    await expect(page.getByText(admin.enrolment.secret)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-enrol");

    const field = page.locator('[name="totp"]');
    await field.fill("2870");
    await page.getByTestId("check-the-code").click();
    await expect(field).toHaveAttribute("aria-invalid", "true");
    await field.fill("287 082");
    await page.getByTestId("check-the-code").click();

    await expect(page.locator('main[data-step="recovery-codes"]')).toBeVisible();
    await expect(page.getByTestId("recovery-codes").getByRole("listitem")).toHaveCount(10);
    await expectAccessible(page);
    await capture(page, info, "admin-recovery-codes");
    await page.getByTestId("saved").click();
    await expect(page.getByTestId("at-a-glance")).toBeVisible();
  });

  test("asks for a code, or a recovery code, and says when one is wrong", async ({ page }, info) => {
    await open(page, "/admin/", { "/admin/v1/session": { json: admin.enrolled } });
    await expect(page.locator('main[data-step="sign-in"]')).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-check");
    await page.getByTestId("other-kind").click();
    await expect(page.locator('[name="recovery"]')).toBeVisible();
    await page.locator('[name="recovery"]').fill("K7Q2M-9XD4");
    await page.getByTestId("sign-in").click();
    await expect(page.locator('[name="recovery"]')).toHaveAttribute("aria-invalid", "true");
  });

  test("shows the server's words when a code is refused", async ({ page }, info) => {
    await open(page, "/admin/", {
      "/admin/v1/session": (_call, request) =>
        request.method() === "POST"
          ? { status: 400, problem: "admin-code-invalid" }
          : { json: admin.enrolled },
    });
    await page.locator('[name="totp"]').fill("123456");
    await page.getByTestId("sign-in").click();
    await expect(page.getByRole("alert")).toContainText(words("That code isn't right, or was already used."));
    await expectAccessible(page);
    await capture(page, info, "admin-check-wrong");
  });
});

test.describe("the console", () => {
  test("opens on the control room: every panel from the rollups, each figure linked to its list", async ({
    page,
  }, info) => {
    await open(page, "/admin/");
    await expect(page.getByTestId("at-a-glance")).toBeVisible();
    // On a phone the sections are behind Menu.
    const menu = page.getByTestId("menu");
    if (await menu.isVisible()) {
      await menu.click();
    }
    await expect(page.getByTestId("admin-nav").getByRole("link")).toHaveCount(37);
    await expect(adminTable(page, "money-INR")).toContainText("₹3,100");
    // The strip at the top: each tile a figure and the way to its list.
    const tile = (href: string) =>
      page
        .getByTestId("at-a-glance")
        .getByRole("listitem")
        .filter({ has: linkTo(page, href) });
    await expect(tile("/admin/settlements/")).toContainText(words("Agrees"));
    await expect(tile("/admin/sessions/?state=RUNNING")).toContainText(
      String(admin.controlRoom.marketplace.sessionsRunning),
    );
    await expect(adminTable(page, "gpu-models")).toContainText("25%");
    await expect(adminTable(page, "supply-hours")).toBeVisible();
    // The funnels open by sign-up week; a week still inside its window says so. All time is the other tab.
    const cohort = adminTable(page, "renters-weeks");
    await expect(cohort.getByRole("row").filter({ hasText: "2026-09-28" })).toContainText("25% (10)");
    await expect(cohort.getByRole("row").filter({ hasText: "2026-10-05" })).toContainText(
      words("24% (6), so far"),
    );
    await page.locator('[data-tab="all-time"]').click();
    await expect(adminTable(page, "renters-totals")).toContainText("33%");
    // What was missed, by GPU class and hour, most missed first; each figure opens the bookings behind it.
    const demand = adminTable(page, "missed-hours");
    await expect(demand.getByRole("row").nth(1)).toContainText(words("12 GB"));
    const behind = 'a[href*="demandClass=12000&demandHour=14&since="][href$="&state=NO_HOST_FREE"]';
    await expect(demand.locator(behind)).toBeVisible();
    const map = adminTable(page, "demand-gap");
    // A cell is only its shade; its number is on hover and read out.
    await expect(map.locator(behind)).toHaveAccessibleName(words(/12 GB at 19:30: 3/));
    await page.locator('[name="measure"]').selectOption("served");
    await expect(adminTable(page, "demand-served")).toBeVisible();
    // The inbox targets' check is failing, and leads to the inbox.
    const check = page
      .getByTestId("checks")
      .getByRole("listitem")
      .filter({ has: linkTo(page, "/admin/inbox/") });
    await expect(check.locator("[data-state]")).toHaveAttribute("data-state", "look");
    // The Installs card: the median minutes to listed, the last installs, and the failures by reason.
    await expect(
      page.getByText(words(`${admin.installs.medianMinutes!.toFixed(1)} min`)).first(),
    ).toBeVisible();
    await expect(adminTable(page, "installs").getByRole("row")).toHaveCount(admin.installs.recent.length + 1);
    await expect(adminTable(page, "install-failures")).toContainText(words("Driver too old: 531.79"));
    // The words behind a failure open under their install; an install that didn't fail has none.
    const stuck = admin.installs.recent.find((install) => install.details.length > 0)!;
    const toggle = adminTable(page, "installs").locator("button[aria-expanded]");
    await expect(toggle).toHaveAttribute("aria-expanded", "false");
    await expect(page.getByText(stuck.details[0]!.detail)).toBeHidden();
    await toggle.click();
    await expect(toggle).toHaveAttribute("aria-expanded", "true");
    await expect(page.getByText(stuck.details[0]!.detail)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-control-room");
  });

  test("the inbox shows what's waiting, who's on it and what's past its target, and says who has what you tried to claim", async ({
    page,
  }, info) => {
    await open(page, "/admin/inbox/", {
      "/admin/v1/queue/[^/]+/claim": { status: 409, problem: "action-refused" },
    });
    const table = adminTable(page, "inbox");
    await expect(table.getByRole("row")).toHaveCount(admin.inbox.items.length + 1);
    await expect(table).toContainText(words("Nikki is on it"));
    await expect(table).toContainText(words("Past its target"));
    await expect(table).toContainText(words("Paused, waiting on the person"));
    // On a phone the sections, the Inbox's count with them, are behind Menu.
    const menu = page.getByTestId("menu");
    if (await menu.isVisible()) {
      await menu.click();
    }
    await expect(page.getByTestId("inbox-count").locator("visible=true")).toHaveAccessibleName(
      words("1 mine, 2 unassigned, 1 breaching"),
    );
    await expectAccessible(page);
    await capture(page, info, "admin-inbox");
    await page.getByTestId("claim").first().click();
    await expect(page.getByRole("alert")).toBeVisible();
  });

  test("a bulk action shows what each item will become, with the counts, before it runs", async ({
    page,
  }, info) => {
    await open(page, "/admin/inbox/", { "/admin/v1/queue/bulk/preview": { json: admin.bulkPreview } });
    await page.getByTestId("select-row").first().check();
    await expect(page.getByTestId("bulk").getByRole("heading")).toContainText("1");
    await page.locator('[name="do"]').selectOption("priority");
    await page.locator('[name="value"]').fill("high");
    await page.getByTestId("preview").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toContainText(words("1 will change, 1 won't"));
    await expect(sheet).toContainText(words("open, low → open, high"));
    await expect(sheet).toContainText(words("It's at that priority already."));
    await expectAccessible(page);
    await capture(page, info, "admin-bulk-preview");
  });

  test("the inbox moves by key: next, select, a range, and the list of keys", async ({ page }) => {
    await open(page, "/admin/inbox/");
    const table = adminTable(page, "inbox");
    await expect(table.getByRole("row")).toHaveCount(admin.inbox.items.length + 1);
    await page.keyboard.press("?");
    await expect(page.getByRole("dialog")).toContainText(words("Claim it"));
    await page.keyboard.press("Escape");
    // The keys wait for a sheet to go, and selecting waits for what this list allows in bulk.
    await expect(page.getByRole("dialog")).toBeHidden();
    await expect(page.getByTestId("select-row").first()).toBeVisible();
    await page.keyboard.press("x");
    await page.keyboard.press("j");
    await page.keyboard.press("j");
    await page.keyboard.press("Shift+X");
    await expect(page.getByTestId("bulk").getByRole("heading")).toContainText("3");
    await page.keyboard.press("m");
    await expect(page.getByRole("dialog")).toContainText(words("Apply a macro?"));
  });

  test("an appeal shows what they said, the decision, the history, and whether the same admin decided", async ({
    page,
  }, info) => {
    await open(page, `/admin/appeals/?id=${admin.appeal.id}`);
    await expect(page.getByText(words("It wasn't me"))).toBeVisible();
    await expect(adminTable(page, "enforcement-history").getByRole("row")).toHaveCount(2);
    await expect(page.getByTestId("keep-the-decision")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-appeal");
  });

  test("the list behind a demand cell says what it's showing and passes every filter to the server", async ({
    page,
  }) => {
    const asked = page.waitForRequest((request) => new URL(request.url()).pathname === "/admin/v1/sessions");
    await open(
      page,
      "/admin/sessions/?demandClass=12000&demandHour=14&since=2026-11-01T00%3A00%3A00.000Z&state=NO_HOST_FREE",
    );
    const query = new URL((await asked).url()).searchParams;
    expect(Object.fromEntries(query)).toMatchObject({
      demandClass: "12000",
      demandHour: "14",
      from: "2026-11-01T00:00:00.000Z",
      state: "NO_HOST_FREE",
    });
    await expect(
      page.getByRole("status").filter({ hasText: words("12 GB GPU asked from 19:30") }),
    ).toBeVisible();
    await expect(linkTo(page.getByRole("main"), "/admin/sessions/")).toBeVisible();
  });

  test("while the control room loads", async ({ page }, info) => {
    await open(page, "/admin/", { "/admin/v1/control-room": "hold" });
    await expect(page.getByTestId("loading")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-dashboard-loading");
  });

  test("when the control room can't be loaded, with a retry that works", async ({ page }, info) => {
    await open(page, "/admin/", { "/admin/v1/control-room": { status: 503 } });
    await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "admin-dashboard-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, routes());
    await page.getByTestId("error").getByRole("button").click();
    await expect(page.getByTestId("at-a-glance")).toBeVisible();
  });

  test("finds users", async ({ page }, info) => {
    await open(page, "/admin/users/");
    await expect(adminTable(page, "users").getByRole("row")).toHaveCount(3);
    await expectAccessible(page);
    await capture(page, info, "admin-users");
  });

  test("says when no user matches", async ({ page }, info) => {
    await open(page, "/admin/users/", { "/admin/v1/users": { json: { users: [], nextCursor: null } } });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-users-empty");
  });

  test("opens a user, and suspending asks why first", async ({ page }, info) => {
    let sent: unknown = null;
    await open(page, `/admin/users/?id=${admin.RENTER_ID}`, {
      [`/admin/v1/users/${admin.RENTER_ID}/suspend`]: (_call, request) => {
        sent = request.postDataJSON();
        return { json: { ...admin.renter, status: "suspended" } };
      },
    });
    await expect(page.getByText(admin.renter.email).first()).toBeVisible();
    await expect(adminTable(page, "credit-grants")).toContainText("₹500.00");
    await expectAccessible(page);
    await capture(page, info, "admin-user");

    await page.getByTestId("suspend").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toContainText(words("their sign-ins and API keys are refused"));
    await sheet.locator('[name="reason"]').fill("spam");
    await sheet.getByTestId("confirm").click();
    await expect(sheet.locator('[name="reason"]')).toHaveAttribute("aria-invalid", "true");
    await expectAccessible(page);
    await capture(page, info, "admin-user-suspend");
    await sheet.locator('[name="reason"]').fill("card testing from this account");
    await sheet.getByTestId("confirm").click();
    await expect(sheet.getByTestId("typed")).toHaveAttribute("aria-invalid", "true");
    await typeToConfirm(sheet);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(sent).toEqual({ reason: "card testing from this account", cause: "other" });
  });

  test("suspending for misconduct as a host says its payouts are held, and a held user shows why", async ({
    page,
  }, info) => {
    let sent: unknown = null;
    await open(page, `/admin/users/?id=${admin.RENTER_ID}`, {
      [`/admin/v1/users/${admin.RENTER_ID}/suspend`]: (_call, request) => {
        sent = request.postDataJSON();
        return { json: { ...admin.renter, status: "suspended", suspensionCause: "host_misconduct" } };
      },
    });
    await page.getByTestId("suspend").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="cause"]').selectOption("host_misconduct");
    await sheet.locator('[name="reason"]').fill("ran renters' jobs on someone else's machine");
    await expectAccessible(page);
    await capture(page, info, "admin-user-suspend-host");
    await typeToConfirm(sheet);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(sent).toEqual({ reason: "ran renters' jobs on someone else's machine", cause: "host_misconduct" });
  });

  test("a user suspended for misconduct as a host says why", async ({ page }) => {
    await open(page, `/admin/users/?id=${admin.RENTER_ID}`, {
      [`/admin/v1/users/${admin.RENTER_ID}`]: {
        json: { ...admin.renter, status: "suspended", suspensionCause: "host_misconduct" },
      },
    });
    await expect(
      page.getByText(words("Misconduct as a host: their payouts are held until it is lifted")),
    ).toBeVisible();
  });

  test("opens a pending host, and shows the server's reason when activating is refused", async ({
    page,
  }, info) => {
    await open(page, `/admin/hosts/?id=${admin.PENDING_HOST_ID}`, {
      [`/admin/v1/hosts/${admin.PENDING_HOST_ID}/activate`]: { status: 409, problem: "action-refused" },
    });
    // Its status, wherever the record opens: in the panel beside the list, or as its own page.
    await expect(page.getByRole("definition").locator('[data-state="pending"]')).toBeVisible();
    await expect(adminTable(page, "certificates")).toBeVisible();
    // Its self-test sits beside Activate: the pilot's admin decides with it in front of them.
    await expect(adminTable(page, "self-test")).toContainText(words("nvidia-smi found no GPU"));
    await expect(adminTable(page, "gpus-now")).toContainText(words("71 °C"));
    await expectAccessible(page);
    await capture(page, info, "admin-host");
    await page.getByTestId("activate").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("passed the canary job");
    await sheet.getByTestId("confirm").click();
    await expect(sheet.getByRole("alert")).toContainText(words("A fixture error."));
    await expectAccessible(page);
    await capture(page, info, "admin-host-refused");
  });

  test("shows a host's score in numbers, and runs a self-test on it with a reason", async ({
    page,
  }, info) => {
    let sent: unknown = null;
    await open(page, `/admin/hosts/?id=${admin.HOST_ID}`, {
      [`/admin/v1/hosts/${admin.HOST_ID}/self-tests`]: (_call, request) => {
        sent = request.postDataJSON();
        return { json: admin.hostSelfTest };
      },
    });
    const score = page.getByTestId("host-score");
    await expect(score).toContainText(words("0.812 (good)"));
    await expect(score).toContainText(words("0.740, 64 Mbit/s"));
    await expect(score).toContainText(words("14 finished, 1 lost to the host"));
    await expect(score).toContainText(words("Upheld reports"));
    await expectAccessible(page);
    await capture(page, info, "admin-host-score");

    await page.getByTestId("run-self-test").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("after a driver update");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(sent).toEqual({ reason: "after a driver update" });
  });

  test("a host's flags from reports, each leading to its report", async ({ page }) => {
    await open(page, `/admin/hosts/?id=${admin.HOST_ID}&tab=flags`, {
      "/admin/v1/disputes/host-flags": {
        json: {
          flags: [
            {
              id: "01a1340a-0000-7000-8000-00000000f101",
              hostId: admin.HOST_ID,
              disputeId: "01a1340a-0000-7000-8000-00000000f102",
              reason: "The GPU ran at half speed.",
              flaggedBy: "Operations",
              createdAt: "2026-10-12T10:00:00Z",
            },
          ],
          nextCursor: null,
        },
      },
    });
    await page.locator('[data-tab="flags"]').click();
    const flags = adminTable(page, "report-flags");
    await expect(flags.getByText(words("The GPU ran at half speed."))).toBeVisible();
    await expect(flags.getByRole("link")).toHaveAttribute("href", /\/admin\/disputes\/\?id=/);
  });

  test("shows when a host was online, and how often it reconnected a day", async ({ page }, info) => {
    await open(page, `/admin/hosts/?id=${admin.HOST_ID}&tab=presence`, {
      [`/admin/v1/hosts/${admin.HOST_ID}/presence`]: {
        json: {
          changes: [
            { state: "online", at: "2026-11-08T09:40:00Z" },
            { state: "offline", at: "2026-11-08T09:38:00Z" },
            { state: "online", at: "2026-11-08T04:00:00Z" },
          ],
          days: [{ day: "2026-11-08", opened: 2 }],
        },
      },
    });
    await page.locator('[data-tab="presence"]').click();
    await expect(adminTable(page, "streams")).toContainText("2026-11-08");
    await expect(adminTable(page, "presence").getByRole("row")).toHaveCount(4);
    await expectAccessible(page);
    await capture(page, info, "admin-host-presence");
  });

  test("a host with no score yet says so, and the button says why when the host can't run one", async ({
    page,
  }) => {
    await open(page, `/admin/hosts/?id=${admin.PENDING_HOST_ID}`, {
      [`/admin/v1/hosts/${admin.PENDING_HOST_ID}/self-test`]: {
        json: {
          ...admin.hostSelfTest,
          canRun: false,
          whyNot: { code: "host-offline", message: "This machine isn't connected right now." },
        },
      },
    });
    await expect(page.getByTestId("host-score").getByTestId("empty")).toBeVisible();
    await expect(page.getByTestId("run-self-test")).toBeDisabled();
    // The server's own reason.
    await expect(page.getByText(words("This machine isn't connected right now."))).toBeVisible();
  });

  test("lists hosts", async ({ page }, info) => {
    await open(page, "/admin/hosts/");
    await expect(adminTable(page, "hosts").getByRole("row")).toHaveCount(3);
    await expectAccessible(page);
    await capture(page, info, "admin-hosts");
  });

  test("opens a running session with its timeline, and a force stop says what it charges", async ({
    page,
  }, info) => {
    await open(page, `/admin/sessions/?id=${admin.SESSION_ID}`);
    await expect(page.getByTestId("timeline")).toBeVisible();
    await expect(adminTable(page, "attempts").getByRole("row")).toHaveCount(2);
    await expectAccessible(page);
    await capture(page, info, "admin-session");
    await page.getByTestId("force-stop").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toContainText(words("₹1.23 so far"));
    await expectAccessible(page);
    await capture(page, info, "admin-session-stop");
  });

  test("lists sessions", async ({ page }, info) => {
    await open(page, "/admin/sessions/");
    await expect(adminTable(page, "sessions")).toContainText(words("fine-tune-lora"));
    await expectAccessible(page);
    await capture(page, info, "admin-sessions");
    // Searching by id stays on the list, with the filter in the address: only `?id=` opens a record.
    await page.locator('[name="session"]').fill(data.reportedSession.id);
    await searchButton(page).click();
    await expect(page).toHaveURL(/[?&]session=/);
    await expect(adminTable(page, "sessions")).toBeVisible();
  });

  test("works the review queue", async ({ page }, info) => {
    await open(page, "/admin/review/");
    await expect(adminTable(page, "review-minutes")).toContainText(words("Only the agent reported it"));
    await expectAccessible(page);
    await capture(page, info, "admin-review");
    await page.getByTestId("charge").click();
    await expect(page.getByRole("dialog")).toContainText("₹0.03");
  });

  test("says when the review queue is empty", async ({ page }, info) => {
    await open(page, "/admin/review/", {
      "/admin/v1/review-minutes": { json: { minutes: [], nextCursor: null } },
    });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-review-empty");
  });

  test("works the reports queue: open reports first, then resolved ones", async ({ page }, info) => {
    await open(page, "/admin/disputes/");
    const table = adminTable(page, "reports");
    const rows = table.getByRole("row");
    await expect(rows).toHaveCount(4);
    await expect(rows.nth(1)).toContainText(words("Open"));
    await expect(rows.nth(1)).toContainText(words("It failed"));
    await expect(rows.nth(2)).toContainText(words("Refunded"));
    await expect(rows.nth(2)).toContainText("₹1.00");
    await expect(rows.nth(3)).toContainText(words("No refund"));
    await expectAccessible(page);
    await capture(page, info, "admin-disputes");
  });

  test("says when there are no reports to answer", async ({ page }, info) => {
    await open(page, "/admin/disputes/", {
      "/admin/v1/disputes": { json: { disputes: [], nextCursor: null } },
    });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-disputes-empty");
  });

  test("opens an open report with the session's evidence, and refunds part of it", async ({ page }, info) => {
    const report = trust.disputeOpen(data.failed);
    let body: { amountPaise: number; reason: string } | null = null;
    await open(page, `/admin/disputes/?id=${report.id}`, {
      [`/admin/v1/disputes/${report.id}/refund`]: (_call, request) => {
        body = request.postDataJSON() as { amountPaise: number; reason: string };
        return {
          json: trust.adminDispute(
            { ...report, state: "refunded", refundPaise: 50 },
            data.me().id,
            data.failed,
          ),
        };
      },
    });
    await expect(
      page.getByText(words("It stopped after 20 minutes with no error in the log.")),
    ).toBeVisible();
    await expect(page.getByTestId("timeline")).toBeVisible();
    await expect(page.getByTestId("minutes")).toBeVisible();
    // Both witnesses saw every charged minute; one more only the agent reported, so it wasn't charged.
    await expect(adminTable(page, "unusual-minutes")).toContainText(words("not covered"));
    await expect(adminTable(page, "report-settlements")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-dispute");

    await page.getByTestId("refund").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toContainText(words("It comes out of the platform's commission first"));
    await expect(sheet).toContainText(words("₹0.20 kept on this session"));
    // More than it cost is refused before anything is sent.
    await sheet.locator('[name="amount"]').fill("99");
    await sheet.locator('[name="reason"]').fill("The job failed on our host.");
    await typeToConfirm(sheet);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toContainText(words("can't be more than the session cost"));
    expect(body).toBeNull();
    await expectAccessible(page);
    await capture(page, info, "admin-dispute-refund");
    await sheet.locator('[name="amount"]').fill("0.50");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(body).toEqual({ amountPaise: 50, reason: "The job failed on our host.", flagHost: false });
  });

  test("closes a report without a refund, with a reason the renter reads", async ({ page }) => {
    const report = trust.disputeOpen(data.failed);
    let body: { reason: string } | null = null;
    await open(page, `/admin/disputes/?id=${report.id}`, {
      [`/admin/v1/disputes/${report.id}/no-refund`]: (_call, request) => {
        body = request.postDataJSON() as { reason: string };
        return { json: trust.adminDispute({ ...report, state: "not_refunded" }, data.me().id, data.failed) };
      },
    });
    await page.getByTestId("no-refund").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet).toContainText(words("The renter reads your reason"));
    await sheet.locator('[name="reason"]').fill("It ran out of memory: the model was too big.");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(body).toEqual({ reason: "It ran out of memory: the model was too big.", flagHost: false });
  });

  test("shows a refunded report: who decided, and where the money came from", async ({ page }, info) => {
    await open(page, `/admin/disputes/?id=${trust.disputeRefunded.id}`);
    const decided = page.getByTestId("decided");
    await expect(decided).toContainText(words("From the commission"));
    await expect(
      page.getByText(words("The adapter file was empty and I paid for the whole run.")),
    ).toBeVisible();
    // No more actions on a resolved report.
    await expect(page.getByTestId("refund")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "admin-dispute-resolved");
  });

  test("while a report loads, and when it can't", async ({ page }, info) => {
    await open(page, "/admin/disputes/", { "/admin/v1/disputes": "hold" });
    await expect(page.getByTestId("loading")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-disputes-loading");
  });

  test("shows the ledger's checks, each night's and an admin's", async ({ page }, info) => {
    await open(page, "/admin/money/");
    const runs = adminTable(page, "wallet-reconciliation");
    await expect(runs).toContainText(words("Balanced"));
    await expect(runs).toContainText(words("all 17 pass"));
    await expectAccessible(page);
    await capture(page, info, "admin-money");
  });

  test("shows the chart of accounts, the trial balance, a wallet's entries and a transaction's legs", async ({
    page,
  }, info) => {
    await open(
      page,
      `/admin/ledger/?account=renter_wallet&owner=${admin.RENTER_ID}&txn=${admin.grant.txnId}`,
    );
    await expect(adminTable(page, "accounts")).toContainText(
      words("What the free credit we give away costs us."),
    );
    await expect(page.getByRole("main").locator('[data-state="balanced"]')).toBeVisible();
    await expect(adminTable(page, "legs")).toContainText(words("Promotions"));
    await expect(linkTo(page.getByRole("main"), `/admin/users/?id=${admin.RENTER_ID}`).first()).toBeVisible();
    await expect(adminTable(page, "ledger")).toContainText(words("Credit grant"));
    await expectAccessible(page);
    await capture(page, info, "admin-ledger");
  });

  test("asks for a fee correction with its legs as the diff, and lists what's posted", async ({
    page,
  }, info) => {
    let asked: unknown = null;
    await open(page, "/admin/adjustments/", {
      "/admin/v1/adjustments": (_call, request) => {
        if (request.method() === "POST") {
          asked = request.postDataJSON();
          return { status: 202, json: admin.approvals.requests[0] };
        }
        return { json: admin.adjustments };
      },
    });
    await expect(adminTable(page, "adjustments")).toContainText(words("settlement setl_Pq1"));
    await page.locator('[name="amount"]').fill("2.36");
    await page.locator('[name="reference"]').fill("settlement setl_Pq2");
    await expect(page.getByText(words("Debits ₹2.36, credits ₹2.36, balanced."))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-adjustments");
    await page.getByTestId("ask-for-approval").first().click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("Razorpay kept a fee we didn't expect");
    await sheet.getByTestId("confirm").click();
    // It goes to another admin: nothing is posted yet.
    await expect(page.getByRole("dialog").getByTestId("asked")).toBeVisible();
    await page.getByRole("dialog").getByTestId("done").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(asked).toEqual({
      template: "fee_correction",
      legs: [
        { account: "gateway_fees", ownerId: null, amountPaise: 236, direction: "debit" },
        { account: "gateway_clearing", ownerId: null, amountPaise: 236, direction: "credit" },
      ],
      reason: "Razorpay kept a fee we didn't expect",
      reference: "settlement setl_Pq2",
      correctsMonth: null,
      currency: "INR",
    });
  });

  test("shows each month's checklist and asks to close the one that's ready", async ({ page }, info) => {
    let asked: unknown = null;
    await open(page, "/admin/months/", {
      "/admin/v1/periods/2026-10/close": (_call, request) => {
        asked = request.postDataJSON();
        return { status: 202, json: admin.approvals.requests[0] };
      },
    });
    const months = adminTable(page, "months");
    await expect(months).toContainText(words("the CA has September"));
    await expect(months).toContainText(words("no run of the ledger's checks since the month ended"));
    // Only the month that's over and ready can be closed; the closed one can be reopened.
    await expect(page.getByTestId("close-month")).toHaveCount(1);
    await expect(page.getByTestId("reopen")).toHaveCount(1);
    await expectAccessible(page);
    await capture(page, info, "admin-months");
    await page.getByTestId("close-month").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("the CA has October");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByRole("dialog").getByTestId("asked")).toBeVisible();
    await page.getByRole("dialog").getByTestId("done").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(asked).toEqual({ reason: "the CA has October" });
  });

  test("shows a batch's preview, who's left out and why, and asks to release it", async ({ page }, info) => {
    let asked: unknown = null;
    await open(page, `/admin/payouts/?batch=${admin.BATCH_ID}`, {
      [`/admin/v1/payouts/batches/${admin.BATCH_ID}/release`]: (_call, request) => {
        asked = request.postDataJSON();
        return { status: 202, json: admin.approvals.requests[0] };
      },
    });
    const hosts = adminTable(page, "payout-batch-items");
    await expect(hosts).toContainText("₹158.40");
    await expect(hosts).toContainText(words("left out: their UPI ID changed too recently"));
    await expect(hosts).toContainText(words("a•••@okicici"));
    await expectAccessible(page);
    await capture(page, info, "admin-payout-batch");
    await page.getByTestId("release").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("the week's payouts, checked");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByRole("dialog").getByTestId("asked")).toBeVisible();
    await page.getByRole("dialog").getByTestId("done").click();
    expect(asked).toEqual({ reason: "the week's payouts, checked" });
  });

  test("shows what disagrees in Razorpay's settlements and resolves an item as a known difference", async ({
    page,
  }, info) => {
    let resolved: unknown = null;
    await open(page, "/admin/settlements/", {
      [`/admin/v1/settlement-items/${admin.SETTLEMENT_ITEM_ID}/resolve`]: (_call, request) => {
        resolved = request.postDataJSON();
        return { json: { ...admin.settlementItems.items[0], state: "resolved" } };
      },
    });
    await expect(adminTable(page, "settlement-items")).toContainText(words("A fee above our rate"));
    await expect(adminTable(page, "settlements")).toContainText(words("UTR90209"));
    await expectAccessible(page);
    await capture(page, info, "admin-settlements");
    await page.getByTestId("resolve").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("UPI costs more for this payment");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(resolved).toEqual({
      resolution: "known_difference",
      adjustmentId: null,
      reason: "UPI costs more for this payment",
    });
  });

  test("shows the month's figures, each linked to its entries, and the liabilities", async ({
    page,
  }, info) => {
    await open(page, "/admin/money-reports/");
    const figures = adminTable(page, "headline");
    await expect(figures).toContainText("₹12,500.00");
    await expect(
      linkTo(
        figures,
        "/admin/ledger/?account=platform_revenue&currency=INR&from=2026-09-30T18%3A30%3A00.000Z&to=2026-10-31T18%3A30%3A00.000Z",
      ).filter({ hasText: "₹2,500.00" }),
    ).toBeVisible();
    await expect(adminTable(page, "breakage")).toContainText("₹400.00");
    await expectAccessible(page);
    await capture(page, info, "admin-money-reports");
  });

  test("finds a payment and shows what the reconciliation found, accepted with a reason", async ({
    page,
  }, info) => {
    let accepted: unknown = null;
    await open(page, "/admin/payments/", {
      [`/admin/v1/payments/mismatches/${admin.MISMATCH_ID}/accept`]: (_call, request) => {
        accepted = request.postDataJSON();
        return { json: { ...admin.paymentReconciliation.mismatches[0], state: "accepted" } };
      },
    });
    await expect(adminTable(page, "payment-mismatches")).toContainText(words("Authorised, not captured"));
    await expect(adminTable(page, "payment-runs")).toContainText(words("nightly"));
    await page.locator('[name="query"]').fill(admin.payment.orderId);
    await searchButton(page).click();
    await expect(adminTable(page, "payments")).toContainText(admin.payment.paymentId);
    await expectAccessible(page);
    await capture(page, info, "admin-payments");
    await page.getByTestId("accept").click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("Razorpay refunds it by itself");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(accepted).toEqual({ reason: "Razorpay refunds it by itself" });
  });

  test("shows the runs, the payouts and the balance, and pays one person again with a reason", async ({
    page,
  }, info) => {
    let retried: unknown = null;
    await open(page, "/admin/payouts/", {
      "/admin/v1/payouts/retry": (_call, request) => {
        retried = request.postDataJSON();
        return { status: 202, json: admin.approvals.requests[0] };
      },
    });
    await expect(adminTable(page, "payouts")).toContainText(words("Bank account closed"));
    await expect(adminTable(page, "payout-runs")).toContainText(words("weekly"));
    await expect(page.getByText(words("short"))).toBeVisible();
    await expect(adminTable(page, "payout-mismatches")).toContainText(words("RazorpayX paid it"));
    await expectAccessible(page);
    await capture(page, info, "admin-payouts");
    await page.getByTestId("retry").click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("the bank is back up");
    await typeToConfirm(page.getByRole("dialog"));
    await page.getByRole("dialog").getByTestId("confirm").click();
    // It goes to another admin: nothing has moved yet.
    await expect(page.getByRole("dialog").getByTestId("asked")).toBeVisible();
    await page.getByRole("dialog").getByTestId("done").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(retried).toEqual({ userId: admin.OWNER_ID, reason: "the bank is back up" });
  });

  test("verifies a PAN and a UPI ID with reasons, and reads a PAN whole only with one", async ({
    page,
  }, info) => {
    let verified: unknown = null;
    await open(page, "/admin/verification/", {
      [`/admin/v1/payouts/verifications/pans/${admin.OWNER_ID}/verify`]: (_call, request) => {
        verified = request.postDataJSON();
        return { json: { ...admin.payoutVerifications.pans[0], state: "verified" } };
      },
    });
    await expect(adminTable(page, "verification-pans")).toContainText(words("••••••234F"));
    await expect(adminTable(page, "verification-upi-ids")).toContainText(words("R K SHARMA"));
    await expectAccessible(page);
    await capture(page, info, "admin-verification");
    await page.getByTestId("verify").click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("photo of the card matches");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(verified).toEqual({ reason: "photo of the card matches" });
  });

  test("waives what a host still owes into chargeback losses, with a reason", async ({ page }, info) => {
    let waived: unknown = null;
    await open(page, "/admin/clawbacks/", {
      [`/admin/v1/clawbacks/${admin.CLAWBACK_ID}/waive`]: (_call, request) => {
        waived = request.postDataJSON();
        return { json: { ...admin.clawbacks.clawbacks[0], state: "waived", outstandingPaise: 0 } };
      },
    });
    await expect(adminTable(page, "clawbacks")).toContainText(words("Owed"));
    await expectAccessible(page);
    await capture(page, info, "admin-clawbacks");
    await page.getByTestId("waive").click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("the host couldn't have known");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByRole("dialog")).toBeHidden();
    expect(waived).toEqual({ reason: "the host couldn't have known" });
  });

  test("lists the CA's files and asks for the month's pack with a reason", async ({ page }, info) => {
    let asked: unknown = null;
    await open(page, "/admin/tax/", {
      "/admin/v1/tax/exports": (_call, request) => {
        if (request.method() === "POST") {
          asked = request.postDataJSON();
          return { status: 202, json: admin.approvals.requests[0] };
        }
        return { json: admin.taxExports };
      },
    });
    await expect(page.locator('[name="month"]')).toHaveValue(/^\d{4}-\d{2}$/);
    await expect(adminTable(page, "ca-files")).toContainText(words("tds-26q"));
    await expect(adminTable(page, "packs")).toContainText("2026-09");
    await expectAccessible(page);
    await capture(page, info, "admin-tax");
    await page.locator('[name="month"]').fill("2026-10");
    await page.getByTestId("ask-for-ca-pack").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="reason"]').fill("October's pack for the CA");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByRole("dialog").getByTestId("asked")).toBeVisible();
    await page.getByRole("dialog").getByTestId("done").click();
    expect(asked).toEqual({ export: "ca-pack", month: "2026-10", reason: "October's pack for the CA" });
  });

  test("approves a refund of bought credit, never more than the renter can have back", async ({
    page,
  }, info) => {
    let approved: unknown = null;
    await open(page, "/admin/refunds/", {
      [`/admin/v1/refunds/${admin.REFUND_ID}/approve`]: (_call, request) => {
        approved = request.postDataJSON();
        return { json: { ...admin.creditRefund, status: "refunding" } };
      },
    });
    const table = adminTable(page, "refunds");
    await expect(table).toContainText(words("I bought more than I need this month."));
    await expect(table).toContainText(words("message #17"));
    await expectAccessible(page);
    await capture(page, info, "admin-refunds");
    await page.getByTestId("approve").click();
    const sheet = page.getByRole("dialog");
    await expect(sheet.locator('[name="amount"]')).toHaveValue("200.00");
    await sheet.locator('[name="amount"]').fill("1000");
    await sheet.locator('[name="reason"]').fill("renter asked, credit unused");
    await typeToConfirm(sheet);
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toContainText(words("can't be more than"));
    await sheet.locator('[name="amount"]').fill("200");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(approved).toEqual({ amountPaise: 20_000, reason: "renter asked, credit unused" });
  });

  test("lists chargebacks by the date evidence is due, and opens one with its evidence", async ({
    page,
  }, info) => {
    await open(page, "/admin/chargebacks/");
    await expect(adminTable(page, "chargebacks")).toContainText("₹150.00");
    await expectAccessible(page);
    await capture(page, info, "admin-chargebacks");
    await adminTable(page, "chargebacks").locator('a[href^="/admin/chargebacks/?"]').first().click();
    await expect(page.getByText(words("Submit the evidence in Razorpay's dashboard"))).toBeVisible();
    await expect(adminTable(page, "paid-sessions")).toBeVisible();
    await expect(page.getByTestId("read-the-log")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-chargeback");
  });

  test("finds a renter's documents and issues a credit note against one", async ({ page }, info) => {
    let noted: unknown = null;
    await open(page, "/admin/invoices/", {
      [`/admin/v1/invoices/${admin.RECEIPT_ID}/credit-notes`]: (_call, request) => {
        noted = request.postDataJSON();
        return { json: admin.receipt };
      },
    });
    await page.locator('[name="renter"]').fill(admin.RENTER_ID);
    await searchButton(page).click();
    await expect(adminTable(page, "invoices")).toContainText(words("IDL2627-000042"));
    await expectAccessible(page);
    await capture(page, info, "admin-invoices");
    await page.getByTestId("credit-note").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="amount"]').fill("50");
    await sheet.locator('[name="reason"]').fill("charged for an hour that failed");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(noted).toEqual({ amountPaise: 5_000, reason: "charged for an hour that failed" });
  });

  test("reads a reported session's log only once the admin has said why, and can flag the host", async ({
    page,
  }) => {
    const report = trust.disputeOpen(data.failed);
    let flagged: unknown = null;
    await open(page, `/admin/disputes/?id=${report.id}`, {
      [`/admin/v1/sessions/${data.failed.id}/log`]: (_call, request) => {
        expect(new URL(request.url()).searchParams.get("reason")).toBe("judging the report on it");
        return { json: { chunks: [{ attempt: 1, seq: 1, text: "epoch 1 loss 2.31\n" }], nextCursor: null } };
      },
      [`/admin/v1/disputes/${report.id}/no-refund`]: (_call, request) => {
        flagged = request.postDataJSON();
        return { json: trust.adminDispute({ ...report, state: "not_refunded" }, data.me().id, data.failed) };
      },
    });
    await expect(page.getByText(words("epoch 1 loss"))).toHaveCount(0);
    await page.getByTestId("read-the-log").click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("judging the report on it");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByText(words("epoch 1 loss 2.31"))).toBeVisible();
    await expect(page.getByTestId("host-record")).toBeVisible();
    await page.getByTestId("no-refund").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="flag-host"]').check();
    await sheet.locator('[name="reason"]').fill("The host stopped it twice.");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toBeHidden();
    expect(flagged).toEqual({ reason: "The host stopped it twice.", flagHost: true });
  });

  test("makes invite codes of a kind and shows them once (ADR 0058)", async ({ page }, info) => {
    let made: unknown = null;
    await open(page, "/admin/invites/", {
      "/admin/v1/invites": (_call, request) => {
        if (request.method() === "POST") {
          made = request.postDataJSON();
          return { json: { codes: ["IDLE-7K2Q-9XMD", "IDLE-3RTW-8HJN"], expiresAt: null }, status: 201 };
        }
        return { json: admin.invites };
      },
    });
    const table = adminTable(page, "invites");
    await expect(table).toContainText(`@${admin.renter.username}`);
    await expect(table).toContainText(words("Renting and hosting"));
    await page.getByTestId("make-invite-codes").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="unlocks"]').selectOption("hosting");
    await expect(sheet).toContainText(words("unlocking hosting"));
    await sheet.locator('[name="count"]').fill("2");
    await sheet.locator('[name="reason"]').fill("Second pilot batch");
    await sheet.getByTestId("confirm").click();
    await expect(page.getByTestId("new-codes").getByRole("listitem")).toHaveCount(2);
    expect(made).toMatchObject({ count: 2, note: "Second pilot batch", unlocks: "hosting" });
    await expectAccessible(page);
    await capture(page, info, "admin-invites");
  });

  test("pauses a flag for two hours with a reason, and asks to run a paused one again", async ({
    page,
  }, info) => {
    const paused: unknown[] = [];
    await open(page, "/admin/flags/", {
      "/admin/v1/flags/bookings.new/pause": (_call, request) => {
        paused.push(request.postDataJSON());
        return { json: { ...admin.flags.items[0], paused: true, version: 2 } };
      },
      "/admin/v1/flags/topups/resume": () => ({ json: admin.approvals.requests[0], status: 202 }),
    });
    const table = adminTable(page, "flags");
    await expect(table).toContainText(words("A wave of failed UPI payments"));
    await expect(table).toContainText(words("runs again"));
    await table
      .getByRole("row")
      .filter({ hasText: words("bookings.new") })
      .getByTestId("pause")
      .click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="for-how-long"]').selectOption("2h");
    await sheet.locator('[name="reason"]').fill("A bad matcher release");
    await sheet.getByTestId("confirm").click();
    await expect(sheet).toHaveCount(0);
    expect(paused).toHaveLength(1);
    expect(paused[0]).toMatchObject({ reason: "A bad matcher release", resumeAutomatically: true });
    await table
      .getByRole("row")
      .filter({ hasText: words("topups") })
      .getByTestId("resume")
      .click();
    const again = page.getByRole("dialog");
    await again.locator('[name="reason"]').fill("Razorpay says the UPI issue is fixed");
    await again.getByTestId("confirm").click();
    await expectAccessible(page);
    await capture(page, info, "admin-flags");
  });

  test("shows the fleet and its rollouts, pauses one at once and asks to widen another", async ({
    page,
  }, info) => {
    const asked: unknown[] = [];
    await open(page, "/admin/fleet/", {
      "/admin/v1/rollouts/0.4.0/pause": (_call, request) => {
        asked.push(request.postDataJSON());
        return { json: admin.rollouts };
      },
      "/admin/v1/rollouts/0.3.9/widen": (_call, request) => {
        asked.push(request.postDataJSON());
        return { json: admin.approvals.requests[0], status: 202 };
      },
      "/admin/v1/agent-versions/0.3.9/mark": (_call, request) => {
        asked.push(request.postDataJSON());
        return { json: admin.approvals.requests[0], status: 202 };
      },
    });
    const rollouts = adminTable(page, "rollouts");
    await expect(rollouts).toContainText(words("paused by itself"));
    await expect(adminTable(page, "agentVersion")).toContainText("0.3.9");
    await expect(adminTable(page, "fleet")).toContainText(words("behind"));
    await rollouts.getByRole("row").filter({ hasText: "0.4.0" }).getByTestId("pause").click();
    const pause = page.getByRole("dialog");
    await pause.locator('[name="reason"]').fill("crashes on the new driver");
    await pause.getByTestId("confirm").click();
    await expect(pause).toHaveCount(0);
    await rollouts.getByRole("row").filter({ hasText: "0.3.9" }).getByTestId("widen").click();
    const widen = page.getByRole("dialog");
    await widen.locator('[name="share"]').selectOption("25");
    await widen.locator('[name="reason"]').fill("the reconnect bug is fixed");
    await widen.getByTestId("confirm").click();
    await expect.poll(() => asked.length).toBe(2);
    expect(asked).toEqual([
      { reason: "crashes on the new driver" },
      { reason: "the reconnect bug is fixed", percent: 25 },
    ]);
    // Each sheet stays open to say another admin has to approve.
    await widen.getByTestId("done").click();
    await expect(widen).toHaveCount(0);
    const versions = adminTable(page, "versions");
    await versions.getByRole("row").filter({ hasText: "0.3.9" }).getByTestId("block").click();
    const block = page.getByRole("dialog");
    await block.locator('[name="hostMessage"]').fill("It loses a job when the laptop sleeps.");
    await block.locator('[name="reason"]').fill("sessions are lost on sleep");
    await block.getByTestId("confirm").click();
    await expect.poll(() => asked.length).toBe(3);
    expect(asked[2]).toEqual({
      mark: "blocked",
      hostMessage: "It loses a job when the laptop sleeps.",
      reason: "sessions are lost on sleep",
    });
    await block.getByTestId("done").click();
    await expect(block).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "admin-fleet");
  });

  test("lists broadcasts and asks to send one to an agent-version range", async ({ page }, info) => {
    let sent: unknown = null;
    await open(page, "/admin/notices/", {
      "/admin/v1/broadcasts": (_call, request) => {
        if (request.method() === "POST") {
          sent = request.postDataJSON();
          return { json: admin.approvals.requests[0], status: 202 };
        }
        return { json: admin.broadcasts };
      },
    });
    await expect(adminTable(page, "broadcasts")).toContainText(words("Please update the IdleO app"));
    await page.getByTestId("write-a-broadcast").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="subject"]').fill("Update your app");
    await sheet.locator('[name="words"]').fill("Version 0.4.0 fixes the reconnects.");
    await sheet.locator('[name="to"]').selectOption("AGENT_VERSIONS");
    await sheet.locator('[name="from-version"]').fill("0.3.0");
    await sheet.locator('[name="to-version"]').fill("0.3.9");
    await sheet.locator('[name="reason"]').fill("the old agents reconnect too often");
    await sheet.getByTestId("confirm").click();
    await expect.poll(() => sent).not.toBeNull();
    expect(sent).toMatchObject({
      audience: "AGENT_VERSIONS",
      minAgentVersion: "0.3.0",
      maxAgentVersion: "0.3.9",
      email: false,
    });
    await expectAccessible(page);
    await capture(page, info, "admin-broadcasts");
  });

  test("reads the audit log", async ({ page }, info) => {
    await open(page, "/admin/audit/");
    await expect(adminTable(page, "audit").getByRole("row")).toHaveCount(3);
    await expect(adminTable(page, "audit")).toContainText(words("Host: activate"));
    await expectAccessible(page);
    await capture(page, info, "admin-audit");
  });
});

test.describe("abuse reviews", () => {
  test("lists what a runner flagged or stopped, open first, with what was done", async ({ page }, info) => {
    await open(page, "/admin/abuse/");
    const reviews = adminTable(page, "abuse");
    await expect(reviews).toContainText(
      words("The job looked up a mining pool; Its numbers look like mining"),
    );
    await expect(reviews).toContainText(
      words("The runner stopped the session and the account was suspended"),
    );
    await expect(reviews).toContainText(words("Confirmed, banned"));
    await expectAccessible(page);
    await capture(page, info, "admin-abuse");
  });

  test("shows an empty queue in words", async ({ page }) => {
    await open(page, "/admin/abuse/", { "/admin/v1/abuse": { json: { items: [], nextCursor: null } } });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
  });

  test("opens a review with its signals, its minutes and its notes", async ({ page }, info) => {
    await open(page, `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`);
    await expect(page.getByText(words("— the runner stopped the session"))).toBeVisible();
    await expect(adminTable(page, "behaviour")).toBeVisible();
    await expect(page.getByText(words("Renter's account is three days old."))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-abuse-review");
  });

  test("clears a review and refunds the session, after a reason", async ({ page }) => {
    let cleared: Record<string, unknown> | null = null;
    await open(page, `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`, {
      [`/admin/v1/abuse/${admin.ABUSE_OPEN_ID}/clear`]: (call, request) => {
        cleared = request.postDataJSON() as Record<string, unknown>;
        return { json: admin.abuseDetail };
      },
    });
    await page.getByTestId("clear-and-refund").click();
    await page.locator('[name="reason"]').fill("a notebook that renders, not a miner");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect.poll(() => cleared).toMatchObject({ reason: "a notebook that renders, not a miner" });
  });

  test("confirms and bans, after a reason", async ({ page }) => {
    let confirmed: Record<string, unknown> | null = null;
    await open(page, `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`, {
      [`/admin/v1/abuse/${admin.ABUSE_OPEN_ID}/confirm`]: (call, request) => {
        confirmed = request.postDataJSON() as Record<string, unknown>;
        return { json: admin.abuseDetail };
      },
    });
    await page.getByTestId("confirm-and-ban").click();
    await page.locator('[name="reason"]').fill("a miner, seen by two people");
    await typeToConfirm(page.getByRole("dialog"));
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect.poll(() => confirmed).toMatchObject({ ban: true, reason: "a miner, seen by two people" });
  });

  test("lists the builds waiting to go on the signed blocklist, and takes one back with a reason", async ({
    page,
  }, info) => {
    let removed: Record<string, unknown> | null = null;
    await open(page, "/admin/abuse/", {
      "/admin/v1/abuse/blocklist-additions/01a1340a-0000-7000-8000-00000000f002/remove": (call, request) => {
        removed = request.postDataJSON() as Record<string, unknown>;
        return { json: admin.noBlocklistAdditions };
      },
    });
    const table = adminTable(page, "blocklist-additions");
    await expect(table).toContainText(words("oldminer"));
    await expect(table).toContainText(words("In the published list"));
    await expect(table).toContainText(words("Waiting to be published"));
    await expectAccessible(page);
    await capture(page, info, "admin-abuse-blocklist");
    await table
      .getByRole("row")
      .filter({ hasText: words("cracker") })
      .getByTestId("take-back")
      .click();
    await page.getByRole("dialog").locator('[name="reason"]').fill("it was a fine program");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect.poll(() => removed).toMatchObject({ reason: "it was a fine program" });
  });

  test("shows an empty list of additions in words", async ({ page }) => {
    await open(page, "/admin/abuse/", {
      "/admin/v1/abuse/blocklist-additions": { json: admin.noBlocklistAdditions },
    });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
  });

  test("adds a flagged program's build to the blocklist from a confirmed review, after a reason", async ({
    page,
  }, info) => {
    let added: Record<string, unknown> | null = null;
    await open(page, `/admin/abuse/?id=${admin.ABUSE_LEARNABLE_ID}`, {
      [`/admin/v1/abuse/${admin.ABUSE_LEARNABLE_ID}/blocklist`]: (call, request) => {
        added = request.postDataJSON() as Record<string, unknown>;
        return { json: admin.blocklistAdditions };
      },
    });
    await expect(page.getByText(words("renamedminer")).first()).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-abuse-learn");
    await page.getByTestId("add-to-blocklist").click();
    const sheet = page.getByRole("dialog");
    await sheet.locator('[name="what"]').selectOption("password_cracker");
    await sheet.locator('[name="reason"]').fill("seen mining on two hosts");
    await sheet.getByTestId("confirm").click();
    await expect
      .poll(() => added)
      .toMatchObject({
        sha256: admin.LEARNABLE_BUILD,
        kind: "password_cracker",
        reason: "seen mining on two hosts",
      });
  });

  test("an open review offers no blocklist action", async ({ page }) => {
    await open(page, `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`);
    await expect(adminTable(page, "behaviour")).toBeVisible();
    await expect(page.getByTestId("add-to-blocklist")).toHaveCount(0);
  });

  test("a note needs five characters, then is kept", async ({ page }) => {
    let noted: Record<string, unknown> | null = null;
    await open(page, `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`, {
      [`/admin/v1/abuse/${admin.ABUSE_OPEN_ID}/notes`]: (call, request) => {
        noted = request.postDataJSON() as Record<string, unknown>;
        return { json: admin.abuseDetail };
      },
    });
    await page.locator('[name="note"]').fill("hi");
    await page.getByTestId("add-the-note").click();
    await expect(page.locator('[name="note"]')).toHaveAttribute("aria-invalid", "true");
    await page.locator('[name="note"]').fill("Asked the renter what it was.");
    await page.getByTestId("add-the-note").click();
    await expect.poll(() => noted).toMatchObject({ note: "Asked the renter what it was." });
  });
});

test.describe("tickets and notices", () => {
  test("lists tickets by due date with the overdue highlighted", async ({ page }, info) => {
    await open(page, "/admin/tickets/");
    await expect(adminTable(page, "tickets")).toContainText(words("Overdue since "));
    await expectAccessible(page);
    await capture(page, info, "admin-tickets");
  });

  test("a privacy request is answered by email, and can start the person's export", async ({
    page,
  }, info) => {
    let answered: Record<string, unknown> | null = null;
    let exported = false;
    await open(page, `/admin/tickets/?id=${support.PRIVACY_TICKET}`, {
      [`/admin/v1/tickets/${support.PRIVACY_TICKET}/answer`]: (call, request) => {
        answered = request.postDataJSON() as Record<string, unknown>;
        return { json: support.adminThread() };
      },
      [`/admin/v1/users/${data.me().id}/exports`]: () => {
        exported = true;
        return { json: { id: "x", state: "requested", requestedAt: data.NOW.toISOString() } };
      },
    });
    await expect(page.getByText(words("Please send me everything you hold about me."))).toBeVisible();
    await expect(page.getByText(words("Never asked for"))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "admin-ticket");
    await page.locator('[name="answer"]').fill("Your file is on its way.");
    await page.getByTestId("send-the-answer").click();
    await expect
      .poll(() => answered)
      .toMatchObject({ message: "Your file is on its way.", status: "waiting" });
    await page.getByTestId("start-an-export").click();
    await page.locator('[name="reason"]').fill("privacy request #1042");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect.poll(() => exported).toBe(true);
  });

  test("a notice goes to the people chosen, after a reason", async ({ page }, info) => {
    let sent: Record<string, unknown> | null = null;
    await open(page, "/admin/notices/", {
      "/admin/v1/notices": (call, request) => {
        sent = request.postDataJSON() as Record<string, unknown>;
        return { json: { noticeId: "n", sent: 1, withoutAddress: [] } };
      },
    });
    await page.locator('[name="accounts"]').fill(data.me().id);
    await page.locator('[name="subject"]').fill("About your account");
    await page.locator('[name="notice"]').fill("Here is what happened.");
    await expectAccessible(page);
    await capture(page, info, "admin-notices");
    await page.getByTestId("email-the-notice").click();
    await page.locator('[name="reason"]').fill("incident 2026-10 notice");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByText(words("Emailed to 1."))).toBeVisible();
    expect(sent).toMatchObject({ userIds: [data.me().id], subject: "About your account" });
  });
});

test.describe("renters' own images", () => {
  test("lists every submission with what its check found, and blocks one after a reason", async ({
    page,
  }, info) => {
    let blocked: Record<string, unknown> | null = null;
    await open(page, "/admin/images/", {
      [`/admin/v1/images/${images.readyImage.id}/block`]: (_call, request) => {
        blocked = request.postDataJSON() as Record<string, unknown>;
        return { json: {}, status: 204 };
      },
    });
    const table = adminTable(page, "images");
    await expect(table).toContainText(words("ghcr.io/asha/train:v3"));
    await expect(table).toContainText(words("private registry"));
    await expect(table).toContainText(words("blocklisted"));
    await expectAccessible(page);
    await capture(page, info, "admin-images");
    await table.locator(`[data-testid="block"][value="${images.readyImage.id}"]`).click();
    await page.locator('[name="reason"]').fill("a renter reported it as a miner");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect.poll(() => blocked).toMatchObject({ reason: "a renter reported it as a miner" });
  });

  test("says when no image has been submitted", async ({ page }) => {
    await open(page, "/admin/images/", { "/admin/v1/images": { json: { items: [], nextCursor: null } } });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
  });
});
