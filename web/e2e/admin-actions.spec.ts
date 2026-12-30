import { expect, test, type Locator, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as admin from "./fixtures-admin";
import { routes } from "./fixtures-admin-routes";
import * as images from "./fixtures-images";
import * as support from "./fixtures-support";
import {
  adminTable,
  API,
  fakeApi,
  onPhone,
  signIn,
  typeToConfirm,
  watchConsole,
  type Answer,
} from "./support";
import { ADMIN_URL } from "./sites";

// The console is the admin site's alone (ADR 0058): every address here is on it.
test.use({ baseURL: ADMIN_URL });

/**
 * Every admin write has been pressed from a screen by some test (ADR 0057): what the other console specs and the role
 * journeys don't reach, here. Each opens the screen a person would use, does what they'd do, and checks the request went.
 * The API answers from fixtures; the journeys against the real stack are admin-roles.spec.ts.
 */

/** The inbox's replies and targets are folded under the work; an admin opens them to change one. */
const openInboxSettings = (page: Page) => page.getByTestId("inbox-settings").click();

const USER = `/admin/users/?id=${admin.RENTER_ID}`;
const HOST = `/admin/hosts/?id=${admin.HOST_ID}`;

type Write = {
  write: string;
  screen: string;
  answers?: Record<string, Answer>;
  /** What a person does, up to and including the press that sends it. */
  does: (page: Page) => Promise<void>;
};

/** Presses the first button with this test id: the one a person would reach first. */
const press = (page: Page, id: string) => page.getByTestId(id).filter({ visible: true }).first().click();

/** Fills the sheet as a person would: its own fields first, a reason, what must be typed, then its confirm button. */
async function sheet(page: Page, fill?: (sheet: Locator) => Promise<void>): Promise<void> {
  const open = page.getByRole("dialog");
  await expect(open).toBeVisible();
  await fill?.(open);
  const reason = open.locator('[name="reason"]');
  if ((await reason.count()) > 0) {
    await reason.fill("A reason a person would give");
  }
  if ((await open.getByTestId("typed").count()) > 0) {
    await typeToConfirm(open);
  }
  await open.locator('button[type="submit"]').click();
}

const pressAndConfirm = (id: string, fill?: (sheet: Locator) => Promise<void>) => async (page: Page) => {
  await press(page, id);
  await sheet(page, fill);
};

const MINE = {
  id: "01a1a7bf-0000-7000-8000-00000000f001",
  name: "Mine",
  shared: false,
  mine: true,
  query: "",
};
const MACRO = {
  id: "01a1a7bf-0000-7000-8000-00000000f002",
  type: "ticket",
  name: "Fixed",
  number: 1,
  body: "Hello, it's fixed.",
  setStatus: null,
  addTag: null,
  setPriority: null,
  version: 1,
};
const NOTE = {
  id: "01a1a7bf-0000-7000-8000-00000000f003",
  body: "They called about this.",
  authorName: "Asha",
  authorId: data.me().id,
  pinned: false,
  mine: true,
  createdAt: data.NOW.toISOString(),
  editedAt: null,
  editable: true,
  mentions: [],
  version: 1,
};
/** A report of a message, still open, about a host an earlier one stopped from sending. */
const PARTY = { deleted: false, restrictedUntil: null, restrictionVersion: null };
const REPORT = {
  id: "01a1a7bf-0000-7000-8000-00000000f004",
  state: "open",
  outcome: null,
  reason: "abuse",
  details: null,
  reporter: "renter",
  reported: admin.OWNER_ID,
  renter: { ...PARTY, id: admin.RENTER_ID, username: "ravi_k" },
  host: {
    ...PARTY,
    id: admin.OWNER_ID,
    username: "dev_s",
    restrictedUntil: new Date(data.NOW.getTime() + 86_400_000).toISOString(),
    restrictionVersion: 1,
  },
  messageId: null,
  createdAt: data.NOW.toISOString(),
  resolvedAt: null,
  version: 1,
};
const THREAD = {
  id: "01a1a7bf-0000-7000-8000-00000000f005",
  sessions: [],
  messages: [
    {
      id: "01a1a7bf-0000-7000-8000-00000000f006",
      sender: "host",
      kind: "text",
      body: "Words someone reported.",
      createdAt: data.NOW.toISOString(),
      reported: true,
      reactions: [],
      versions: [],
      version: 1,
    },
  ],
};
const REPORT_SCREEN = `/admin/message-reports/?id=${REPORT.id}`;
const REPORTED = { [`/admin/v1/message-reports/${REPORT.id}`]: { json: REPORT } };
const HELD_SPEED = {
  state: "held",
  gflops: 5200,
  measuredAt: data.NOW.toISOString(),
  method: 1,
  seconds: 30,
  why: null,
};

const STEPS = { enforcements: [admin.enforcement], renterStrikes: 1, hostStrikes: 0, nextCursor: null };
const APPROVAL = admin.approvals.requests[0]!;

const WRITES: Write[] = [
  { write: "DELETE /session", screen: "/admin/", does: (page) => press(page, "leave-the-console") },
  {
    write: "POST /views",
    screen: "/admin/users/",
    does: async (page) => {
      await press(page, "save-view");
      await page.locator('[name="view-name"]').fill("Mine");
      await page.getByTestId("save").click();
    },
  },
  {
    write: "DELETE /views/{id}",
    screen: "/admin/users/",
    answers: { "/admin/v1/views": { json: { views: [MINE] } } },
    does: (page) => press(page, "delete-view"),
  },
  { write: "POST /exports", screen: "/admin/users/", does: pressAndConfirm("export-csv") },
  {
    write: "POST /adjustments/{id}/reverse",
    screen: "/admin/adjustments/",
    answers: { "/admin/v1/adjustments": { json: admin.adjustments } },
    does: pressAndConfirm("reverse", (open) => open.locator('[name="reference"]').fill("Ticket 1042")),
  },
  {
    write: "POST /admins/sessions/{id}/end",
    screen: "/admin/security/",
    does: (page) => adminTable(page, "admin-sessions").getByTestId("end").first().click(),
  },
  {
    write: "POST /admins/{id}/roles/{role}/grant",
    screen: "/admin/security/",
    does: pressAndConfirm("give"),
  },
  {
    write: "POST /admins/{id}/roles/{role}/remove",
    screen: "/admin/security/",
    does: async (page) => {
      await adminTable(page, "admins").getByTestId("remove").first().click();
      await sheet(page);
    },
  },
  {
    write: "POST /appeals/{id}/attachments/{upload}/open",
    screen: `/admin/appeals/?id=${admin.appeal.id}`,
    answers: {
      [`/admin/v1/appeals/${admin.appeal.id}`]: {
        json: {
          appeal: {
            ...admin.appeal,
            attachments: [{ id: "01a1a7bf-0000-7000-8000-00000000f004", name: "receipt.pdf", size: 1024 }],
          },
          enforcement: admin.enforcement,
          history: [admin.enforcement],
        },
      },
    },
    does: pressAndConfirm("open-file"),
  },
  {
    write: "POST /appeals/{id}/decide",
    screen: `/admin/appeals/?id=${admin.appeal.id}`,
    does: pressAndConfirm("keep-the-decision"),
  },
  { write: "POST /approvals/{id}/approve", screen: "/admin/approvals/", does: pressAndConfirm("approve") },
  { write: "POST /approvals/{id}/reject", screen: "/admin/approvals/", does: pressAndConfirm("reject") },
  {
    write: "POST /approvals/{id}/cancel",
    screen: "/admin/approvals/",
    answers: {
      "/admin/v1/approvals": {
        json: { requests: [{ ...APPROVAL, requestedBy: data.me().id, mine: true }], nextCursor: null },
      },
    },
    does: pressAndConfirm("cancel"),
  },
  {
    write: "POST /approvals/{id}/download",
    screen: "/admin/approvals/",
    answers: {
      "/admin/v1/approvals": {
        json: { requests: [{ ...APPROVAL, state: "done", downloadable: true }], nextCursor: null },
      },
    },
    does: (page) => press(page, "fetch-the-file"),
  },
  {
    write: "POST /broadcasts/{id}/cancel",
    screen: "/admin/notices/",
    answers: { "/admin/v1/broadcasts": { json: admin.broadcasts } },
    does: pressAndConfirm("cancel"),
  },
  {
    write: "POST /credit-grants",
    screen: USER,
    does: pressAndConfirm("grant-credit", (open) => open.locator('[name="amount"]').fill("500")),
  },
  {
    write: "POST /invites/with-credit",
    screen: "/admin/invites/",
    does: pressAndConfirm("invite-a-friend"),
  },
  { write: "POST /invites/{id}/cancel", screen: "/admin/invites/", does: pressAndConfirm("cancel-invite") },
  {
    write: "POST /invites/{id}/credit",
    screen: "/admin/invites/",
    does: pressAndConfirm("give-owed-credit"),
  },
  { write: "POST /credit-grants/{id}/reverse", screen: USER, does: pressAndConfirm("reverse") },
  {
    write: "POST /users/{id}/unsuspend",
    screen: USER,
    answers: { [`/admin/v1/users/${admin.RENTER_ID}`]: { json: { ...admin.renter, status: "suspended" } } },
    does: pressAndConfirm("reinstate"),
  },
  {
    write: "POST /users/{id}/sign-out-everywhere",
    screen: USER,
    does: pressAndConfirm("sign-out-everywhere"),
  },
  {
    write: "POST /users/{id}/deletion/legal-order",
    screen: USER,
    does: pressAndConfirm("erase-under-a-legal"),
  },
  {
    write: "POST /enforcements",
    screen: `${USER}&tab=enforcement`,
    answers: { "/admin/v1/enforcements": { json: STEPS } },
    does: pressAndConfirm("take-a-step"),
  },
  {
    write: "POST /enforcements/{id}/lift",
    screen: `${USER}&tab=enforcement`,
    answers: { "/admin/v1/enforcements": { json: STEPS } },
    does: pressAndConfirm("lift"),
  },
  { write: "POST /hosts/{id}/suspend", screen: HOST, does: pressAndConfirm("suspend") },
  { write: "POST /hosts/{id}/revoke-certificates", screen: HOST, does: pressAndConfirm("revoke") },
  {
    write: "POST /images/{id}/unblock",
    screen: "/admin/images/",
    answers: {
      "/admin/v1/images": {
        json: {
          items: [{ ...images.adminImages().items[0]!, state: "blocked", reason: "admin" }],
          nextCursor: null,
        },
      },
    },
    does: pressAndConfirm("unblock"),
  },
  {
    write: "POST /notes",
    screen: `${USER}&tab=notes`,
    does: async (page) => {
      await page.locator('[name="note"]').fill("They called about this.");
      await press(page, "add-the-note");
    },
  },
  {
    write: "POST /notes/{id}/edit",
    screen: `${USER}&tab=notes`,
    answers: { "/admin/v1/notes": { json: { notes: [NOTE] } } },
    does: async (page) => {
      const notes = page.getByTestId("notes");
      await notes.getByTestId("change").click();
      await notes.locator('[name="edit-note"]').fill("They called, twice.");
      await notes.getByTestId("save").click();
    },
  },
  {
    write: "POST /notes/{id}/change",
    screen: `${USER}&tab=notes`,
    answers: { "/admin/v1/notes": { json: { notes: [NOTE] } } },
    does: (page) => press(page, "pin"),
  },
  {
    write: "POST /records/{subject}/{id}/tags/{tag}",
    screen: USER,
    does: async (page) => {
      await page.locator('[name="add-tag"]').selectOption("vip");
    },
  },
  {
    write: "POST /records/{subject}/{id}/tags/{tag}/remove",
    screen: USER,
    answers: {
      "/admin/v1/records/[^/]+/[^/]+/tags": {
        json: { tags: [{ id: "vip", label: "VIP", colour: "running" }] },
      },
    },
    does: (page) => press(page, "remove-tag-vip"),
  },
  {
    write: "POST /personal-data/reveal",
    screen: "/admin/verification/",
    does: pressAndConfirm("reveal"),
  },
  {
    write: "POST /session/step-up",
    screen: "/admin/verification/",
    answers: { "/admin/v1/personal-data/reveal": { status: 403, problem: "step-up-required" } },
    does: async (page) => {
      await pressAndConfirm("reveal")(page);
      const ask = page.getByRole("dialog");
      await ask.locator('[name="totp"]').fill("123456");
      await ask.locator('button[type="submit"]').click();
    },
  },
  {
    write: "POST /passkeys/options",
    screen: "/admin/security/",
    does: async (page) => {
      await page.locator('[name="passkey-name"]').fill("My key");
      await press(page, "add-a-passkey");
    },
  },
  {
    write: "POST /passkeys",
    screen: "/admin/security/",
    answers: {
      "/admin/v1/passkeys/options": {
        json: {
          challengeId: "01a1a7bf-0000-7000-8000-00000000f005",
          challenge: "AAAAAAAAAAAAAAAAAAAAAA",
          rpId: "localhost",
          rpName: "IdleO",
          userId: "AAAAAAAAAAAAAAAAAAAAAA",
          userName: "asha",
          userDisplayName: "Asha",
          algorithms: [-7],
          exclude: [],
          timeoutMs: 60_000,
        },
      },
    },
    does: async (page) => {
      const client = await page.context().newCDPSession(page);
      await client.send("WebAuthn.enable");
      await client.send("WebAuthn.addVirtualAuthenticator", {
        options: {
          protocol: "ctap2",
          transport: "internal",
          hasResidentKey: true,
          hasUserVerification: true,
          isUserVerified: true,
        },
      });
      await page.locator('[name="passkey-name"]').fill("My key");
      await press(page, "add-a-passkey");
    },
  },
  {
    write: "POST /session/passkey-options",
    screen: "/admin/",
    answers: { "/admin/v1/session": { json: { ...admin.enrolled, passkeys: true } } },
    does: (page) => press(page, "use-my-passkey"),
  },
  {
    write: "POST /payments/reconciliation",
    screen: "/admin/payments/",
    does: pressAndConfirm("run-a-day-now"),
  },
  {
    write: "POST /payouts/reconciliation",
    screen: "/admin/payouts/",
    does: pressAndConfirm("run-a-day-now"),
  },
  { write: "POST /payouts/runs", screen: "/admin/payouts/", does: pressAndConfirm("prepare-a-batch-now") },
  {
    write: "POST /payouts/mismatches/{id}/accept",
    screen: "/admin/payouts/",
    does: pressAndConfirm("accept"),
  },
  {
    write: "POST /payouts/batches/{id}/refresh",
    screen: `/admin/payouts/?batch=${admin.BATCH_ID}`,
    does: pressAndConfirm("refresh-the-preview"),
  },
  {
    write: "POST /payouts/verifications/pans/{userId}/reject",
    screen: "/admin/verification/",
    does: pressAndConfirm("reject"),
  },
  {
    write: "POST /payouts/verifications/upi-ids/{id}/approve",
    screen: "/admin/verification/",
    does: async (page) => {
      await adminTable(page, "verification-upi-ids")
        .locator('[data-testid="approve"], [data-testid="verify"]')
        .first()
        .click();
      await sheet(page);
    },
  },
  {
    write: "POST /payouts/verifications/upi-ids/{id}/reject",
    screen: "/admin/verification/",
    does: async (page) => {
      await adminTable(page, "verification-upi-ids").getByTestId("reject").first().click();
      await sheet(page);
    },
  },
  {
    write: "POST /periods/{month}/reopen",
    screen: "/admin/months/",
    answers: {
      "/admin/v1/periods": {
        json: {
          ...admin.periods,
          months: admin.periods.months.map((period) => ({
            ...period,
            state: "closed",
            closedAt: data.NOW.toISOString(),
          })),
        },
      },
    },
    does: pressAndConfirm("reopen"),
  },
  {
    write: "POST /queue/macros",
    screen: "/admin/inbox/",
    does: async (page) => {
      await openInboxSettings(page);
      await page.locator('[name="name"]').fill("Fixed");
      await page.locator('[name="body"]').fill("Hello, it's fixed.");
      await press(page, "add");
    },
  },
  {
    write: "POST /queue/macros/{id}",
    screen: "/admin/inbox/",
    answers: { "/admin/v1/queue/macros": { json: { macros: [MACRO], nextCursor: null } } },
    does: async (page) => {
      await openInboxSettings(page);
      await adminTable(page, "macros").getByTestId("change").click();
      await sheet(page);
    },
  },
  {
    write: "POST /queue/macros/{id}/retire",
    screen: "/admin/inbox/",
    answers: { "/admin/v1/queue/macros": { json: { macros: [MACRO], nextCursor: null } } },
    does: async (page) => {
      await openInboxSettings(page);
      await pressAndConfirm("retire")(page);
    },
  },
  {
    write: "POST /queue/sla/{sla}",
    screen: "/admin/inbox/",
    does: async (page) => {
      await openInboxSettings(page);
      await adminTable(page, "targets").getByTestId("change").first().click();
      await sheet(page);
    },
  },
  {
    write: "POST /queue/{id}/assign",
    screen: "/admin/inbox/",
    answers: {
      "/admin/v1/notes/mentionable": { json: { admins: [{ id: data.me().id, name: "Asha" }] } },
    },
    does: pressAndConfirm("assign"),
  },
  {
    write: "POST /queue/{id}/macro",
    screen: "/admin/inbox/",
    answers: {
      "/admin/v1/queue/macros": { json: { macros: [MACRO], nextCursor: null } },
      "/admin/v1/queue/[^/]+/macros/[^/]+": {
        json: { body: MACRO.body, setStatus: null, addTag: null, setPriority: null },
      },
    },
    does: pressAndConfirm("macro", async (open) => {
      await open.locator('[name="macro"]').selectOption({ label: MACRO.name });
    }),
  },
  { write: "POST /queue/{id}/priority", screen: "/admin/inbox/", does: pressAndConfirm("priority") },
  {
    write: "POST /queue/bulk/{id}/undo",
    screen: "/admin/users/",
    answers: {
      "/admin/v1/queue/bulk/preview": { json: admin.bulkPreviewOfAList },
      "/admin/v1/queue/bulk": { json: admin.bulkRunning },
      [`/admin/v1/queue/bulk/${admin.bulkRunning.id}`]: { json: admin.bulkRunning },
    },
    does: async (page) => {
      await page.getByTestId("select-row").first().check();
      await page.getByTestId("bulk").locator('[name="value"]').fill("vip");
      await press(page, "preview");
      await sheet(page);
      await pressAndConfirm("undo")(page);
    },
  },
  {
    write: "POST /markets/{country}/open",
    screen: "/admin/markets/",
    does: async (page) => {
      await page.locator('[name="country"]').fill("DE");
      await pressAndConfirm("open-DE-renting")(page);
    },
  },
  {
    write: "POST /markets/{country}/close",
    screen: "/admin/markets/",
    does: pressAndConfirm("close-IN-renting"),
  },
  {
    write: "POST /markets/{country}/settings",
    screen: "/admin/markets/",
    does: async (page) => {
      await page.locator('[name="country"]').fill("DE");
      await pressAndConfirm("set-up-DE", async (open) => {
        await open.locator('[name="paymentProvider"]').selectOption("stripe");
      })(page);
    },
  },
  {
    write: "POST /live-money/{approval}",
    screen: "/admin/markets/",
    does: pressAndConfirm("record-razorpay-payments", async (open) => {
      await open.locator('[name="document"]').fill("Approval to collect, ref 3");
      await open.locator('[name="documentDate"]').fill("2026-09-14");
      await open.locator('[name="givenBy"]').fill("Razorpay's onboarding team");
    }),
  },
  {
    write: "POST /live-money/{approval}/withdraw",
    screen: "/admin/markets/",
    does: pressAndConfirm("withdraw-ca"),
  },
  {
    write: "POST /unit-economics/prices",
    screen: "/admin/unit-economics/",
    does: pressAndConfirm("change-storage-gb-month"),
  },
  {
    write: "POST /unit-economics/fixed-costs",
    screen: "/admin/unit-economics/",
    does: pressAndConfirm("add-fixed-cost", async (open) => {
      await open.locator('[name="item"]').fill("Domain");
      await open.locator('[name="amount"]').fill("100");
    }),
  },
  {
    write: "POST /users/{id}/number-check/clear",
    screen: "/admin/number-checks/",
    does: pressAndConfirm("its-theirs"),
  },
  {
    write: "POST /users/{id}/number-check/refuse",
    screen: "/admin/number-checks/",
    does: pressAndConfirm("not-theirs"),
  },
  {
    write: "POST /sanctions-matches/{id}/clear",
    screen: "/admin/sanctions/",
    does: pressAndConfirm("someone-else"),
  },
  {
    write: "POST /sanctions-matches/{id}/confirm",
    screen: "/admin/sanctions/",
    does: pressAndConfirm("its-them"),
  },
  { write: "POST /reconciliation", screen: "/admin/money/", does: pressAndConfirm("run-the-check-now") },
  { write: "POST /refunds/{id}/decline", screen: "/admin/refunds/", does: pressAndConfirm("decline") },
  {
    write: "POST /review-minutes/{sessionId}/{minuteIndex}/charge",
    screen: "/admin/review/",
    does: pressAndConfirm("charge"),
  },
  {
    write: "POST /review-minutes/{sessionId}/{minuteIndex}/waive",
    screen: "/admin/review/",
    does: pressAndConfirm("waive"),
  },
  {
    write: "POST /sessions/{id}/stop",
    screen: `/admin/sessions/?id=${admin.SESSION_ID}`,
    does: pressAndConfirm("force-stop"),
  },
  {
    write: "POST /settlements/fetch",
    screen: "/admin/settlements/",
    does: pressAndConfirm("fetch-a-day-now"),
  },
  {
    write: "POST /hosts/{id}/gpu-speed",
    screen: HOST,
    answers: {
      [`/admin/v1/hosts/${admin.HOST_ID}`]: {
        json: { ...admin.host, gpus: admin.host.gpus.map((gpu) => ({ ...gpu, speed: HELD_SPEED })) },
      },
    },
    does: pressAndConfirm("show-speed"),
  },
  {
    write: "POST /message-reports/{id}/warn",
    screen: REPORT_SCREEN,
    answers: REPORTED,
    does: pressAndConfirm("warn"),
  },
  {
    write: "POST /message-reports/{id}/restrict",
    screen: REPORT_SCREEN,
    answers: REPORTED,
    does: pressAndConfirm("stop-sending"),
  },
  {
    write: "POST /message-reports/{id}/resolve",
    screen: REPORT_SCREEN,
    answers: REPORTED,
    does: pressAndConfirm("close-report"),
  },
  {
    write: "POST /message-restrictions/{userId}/lift",
    screen: REPORT_SCREEN,
    answers: REPORTED,
    does: pressAndConfirm("lift"),
  },
  {
    write: "POST /message-reports/{id}/thread",
    screen: REPORT_SCREEN,
    answers: { ...REPORTED, [`/admin/v1/message-reports/${REPORT.id}/thread`]: { json: THREAD } },
    does: pressAndConfirm("read-thread"),
  },
  {
    write: "POST /message-reports/{id}/messages/{messageId}/hide",
    screen: REPORT_SCREEN,
    answers: { ...REPORTED, [`/admin/v1/message-reports/${REPORT.id}/thread`]: { json: THREAD } },
    does: async (page) => {
      await pressAndConfirm("read-thread")(page);
      await pressAndConfirm("hide-message")(page);
    },
  },
  { write: "POST /users/{id}/usernames/reset", screen: USER, does: pressAndConfirm("reset-username") },
  {
    write: "POST /notifications/read",
    screen: "/admin/",
    answers: { "/admin/v1/notifications": { json: data.inbox(3) } },
    does: async (page) => {
      await page.locator("[data-bell]").filter({ visible: true }).first().click();
      await press(page, "mark-all-read");
    },
  },
  {
    write: "POST /tags",
    screen: "/admin/security/",
    does: async (page) => {
      const tags = page.getByTestId("tags");
      await tags.locator('[name="short-name"]').fill("partner");
      await tags.locator('[name="says"]').fill("Partner");
      await press(page, "add-or-change-the");
    },
  },
  {
    write: "POST /tickets/{id}/status",
    screen: `/admin/tickets/?id=${support.PRIVACY_TICKET}`,
    does: pressAndConfirm("mark"),
  },
];

test.describe("every admin write from its screen", () => {
  test.beforeEach(async ({ page }, info) => {
    test.skip(
      onPhone(info) || info.project.name.includes("dark"),
      "the action is the same in each: once, on a laptop",
    );
    await page.clock.setFixedTime(data.NOW);
  });

  for (const { write, screen, answers, does } of WRITES) {
    test(write, async ({ page }) => {
      const finish = watchConsole(page);
      const [method, template] = write.split(" ") as [string, string];
      const path = new RegExp(`^/admin/v1${template.replace(/\{[^}]+\}/g, "[^/]+")}$`);
      const sent = page.waitForRequest(
        (request) => request.method() === method && path.test(new URL(request.url()).pathname),
      );
      await fakeApi(page, routes(answers));
      // Whatever a write isn't told to answer succeeds with nothing: this is about the press, the sheets are tested
      // by admin-screens.spec.ts.
      await page.route(`${API}/admin/v1/**`, async (route) => {
        const asked = route.request();
        const known =
          answers &&
          Object.keys(answers).some((key) => new RegExp(`^${key}$`).test(new URL(asked.url()).pathname));
        if (["POST", "PUT", "DELETE"].includes(asked.method()) && !known) {
          await route.fulfill({
            status: 200,
            json: {},
            headers: { "Access-Control-Allow-Origin": asked.headers().origin ?? "*" },
          });
          return;
        }
        await route.fallback();
      });
      await signIn(page, "asha", screen);
      await does(page);
      await sent;
      finish();
    });
  }
});
