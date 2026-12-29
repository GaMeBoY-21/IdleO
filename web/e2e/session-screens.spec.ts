import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as trust from "./fixtures-trust";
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
 * The live session and All sessions in every state (web/DESIGN.md "States"), light and dark, phone and laptop. The
 * API answers from fixtures; the event stream sends one snapshot and closes, so the screen reopens it now and then.
 */
type Session = data.Session;

const snapshot = (session: Session) => ({ events: `event: session\ndata: ${JSON.stringify(session)}\n\n` });

function api(session: Session, overrides: Record<string, Answer> = {}): Record<string, Answer> {
  return {
    "/v1/me": { json: data.me() },
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions/[^/]+/events": snapshot(session),
    "/v1/sessions/[^/]+/logs": {
      json: { chunks: data.logChunks(session), nextCursor: "after-6", complete: session.settled },
    },
    "/v1/sessions/[^/]+/outputs": { json: data.outputs },
    "/v1/sessions/[^/]+/rating": { json: trust.ratingOpen(session) },
    "/v1/disputes": { json: trust.disputesPage([]) },
    "/v1/sessions/[^/]+": { json: session },
    "/v1/uploads/[^/]+": { json: data.sessionUpload },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
    ...overrides,
  };
}

let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

const open = (session: Session) => `/session/?id=${session.id}`;
/** The session screen says which state it's in; its headline is the state's own words. */
const inState = (page: Page, state: string) =>
  expect(page.getByTestId("session")).toHaveAttribute("data-state", state);
/** "How did it go?": rated or not, open or closed. */
const rating = (page: Page) => region(page, "rating-title");
const star = (page: Page, stars: number) => rating(page).locator(`button[value="${stars}"]`);

test.describe("a session", () => {
  test("running, live, with its logs and checkpoints", async ({ page }, info) => {
    await fakeApi(page, api(data.running));
    await signIn(page, "asha", open(data.running));
    // A phone's title says what it is doing and where; a laptop's dark tile names the service, with the GPU in its own tile.
    await expect(
      page.getByRole("heading", {
        name: onPhone(info) ? words("Fine-tuning on an RTX 4080 Laptop") : words("Fine-tune a model"),
      }),
    ).toBeVisible();
    await inState(page, "RUNNING");
    await expect(page.getByText(words("Started 22 min ago"))).toBeVisible();
    await expect(page.locator("[data-pulse]")).toBeVisible();
    await expect(page.getByText(words("of about 45 min"))).toBeVisible();
    await expect(page.getByText(words("₹3.08")).first()).toBeVisible();
    // The GPU's own line: a checkpoint's row names the GPU too, after other words.
    await expect(page.getByText(words("RTX 4080 Laptop · 12 GB"), { exact: true })).toBeVisible();
    await expect(page.getByText(words("97% busy · 71°C"))).toBeVisible();
    await expect(page.getByText(words(/^Last checkpoint saved/))).toBeVisible();
    await expect(page.getByTestId("stop")).toBeVisible();
    await expect(page.getByTestId("live")).toBeVisible();
    if (!onPhone(info)) {
      await expect(page.locator('[data-stop="gpu"]')).toHaveAttribute("data-state", "done");
      // The running fine-tune holds a model and its data, each 46 MB here (one answer for every upload): the route says what
      // they come to together, where it once said the first one's size.
      await expect(page.locator('[data-stop="data"]')).toContainText(words("92 MB · 2 files"));
      await expect(page.getByTestId("log-panel")).toContainText(words("loading the model in 4-bit"));
    } else {
      await expect(page.locator('[aria-controls="logs-panel"]')).toHaveAttribute("aria-expanded", "false");
    }
    await expectAccessible(page);
    await capture(page, info, "session-running");
  });

  test("with a model folder and its examples: each input by its label, and one total", async ({
    page,
  }, info) => {
    await fakeApi(
      page,
      api(data.foundWithTwoInputs, {
        "/v1/uploads/[^/]+": (_call, request) => ({
          json: data.twoInputUploads[new URL(request.url()).pathname.split("/").pop()!] ?? data.sessionUpload,
        }),
      }),
    );
    await signIn(page, "asha", open(data.foundWithTwoInputs));
    if (!onPhone(info)) {
      // Your request: a line for each input, with its own size; the route's Uploaded step, both together.
      const request = region(page, "request-title");
      await expect(request).toContainText(words("Your model"));
      await expect(request).toContainText(words("my-llm · 4.2 GB · 9 files"));
      await expect(request).toContainText(words("Your training data"));
      await expect(request).toContainText(words("train.jsonl · 68 KB"));
      await expect(page.locator('[data-stop="data"]')).toContainText(words("4.2 GB · 10 files"));
    } else {
      await expect(
        page
          .getByRole("listitem")
          .filter({ hasText: words("Your model · 4.2 GB · 9 files") })
          .last(),
      ).toBeVisible();
      await expect(
        page
          .getByRole("listitem")
          .filter({ hasText: words("Your training data · 68 KB") })
          .last(),
      ).toBeVisible();
    }
    await expectAccessible(page);
    await capture(page, info, "session-two-inputs");
  });

  test("running, with the logs open on a phone", async ({ page }, info) => {
    test.skip(info.project.name.includes("laptop"), "the logs are open on a laptop already");
    await fakeApi(page, api(data.running));
    await signIn(page, "asha", open(data.running));
    await page.locator('[aria-controls="logs-panel"]').click();
    await expect(page.getByTestId("log-panel")).toContainText(words("epoch 1 step"));
    await expectAccessible(page);
    await capture(page, info, "session-running-logs");
  });

  test("asking before it stops", async ({ page }, info) => {
    const finishing: Session = {
      ...data.running,
      state: "FINISHING",
      events: [
        ...data.running.events,
        { state: "FINISHING", reason: "renter_stopped", at: data.NOW.toISOString() },
      ],
    };
    // Once stopped, the server says so everywhere, as the real one would: the stream reopens with the new state.
    let stopped = false;
    await fakeApi(
      page,
      api(data.running, {
        "/v1/sessions/[^/]+/stop": () => {
          stopped = true;
          return { json: finishing };
        },
        "/v1/sessions/[^/]+/events": () => snapshot(stopped ? finishing : data.running),
        "/v1/sessions/[^/]+": () => ({ json: stopped ? finishing : data.running }),
      }),
    );
    await signIn(page, "asha", open(data.running));
    await page.getByTestId("stop").click();
    const dialog = page.getByRole("dialog");
    await expect(dialog).toContainText(words("Charging ends when it stops"));
    // On a phone the dialog's button opens under the finger that pressed Stop: hovered, it must keep its contrast.
    await dialog.getByTestId("confirm").hover();
    await expectAccessible(page);
    await page.mouse.move(0, 0);
    await capture(page, info, "session-stop-dialog");
    await dialog.getByTestId("confirm").click();
    await expect(dialog).toBeHidden();
    await inState(page, "FINISHING");
  });

  test("starting on its GPU", async ({ page }, info) => {
    await fakeApi(page, api(data.finding));
    await signIn(page, "asha", open(data.finding));
    await inState(page, "REQUESTED");
    if (onPhone(info)) {
      await expect(page.locator('[data-stop="data"]')).toContainText(words("46 MB"));
    } else {
      await expect(region(page, "request-title")).toContainText(words("dataset.jsonl"));
    }
    await expect(page.getByText(words(/Nothing is charged until it runs/)).first()).toBeVisible();
    await expect(page.getByTestId("cancel-request")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-starting");
  });

  test("cancelled before it starts: nothing charged", async ({ page }, info) => {
    // On the real stack a free host takes a request within a second, so this is the screen's side; the control
    // plane's tests cancel in every state that can be cancelled.
    // A service that is offered (a test job isn't, and has no "Try again").
    const cancelled: Session = {
      ...data.finding,
      templateId: "qlora-finetune",
      state: "CANCELLED",
      settled: true,
      reservedPaise: 0,
      endedAt: data.NOW.toISOString(),
      events: [
        ...data.finding.events,
        { state: "CANCELLED", reason: "renter_cancelled", at: data.NOW.toISOString() },
      ],
    };
    let cancelledNow = false;
    await fakeApi(
      page,
      api(data.finding, {
        "/v1/sessions/[^/]+/cancel": () => {
          cancelledNow = true;
          return { json: cancelled };
        },
        "/v1/sessions/[^/]+/events": () => snapshot(cancelledNow ? cancelled : data.finding),
        "/v1/sessions/[^/]+": () => ({ json: cancelledNow ? cancelled : data.finding }),
      }),
    );
    await signIn(page, "asha", open(data.finding));
    await page.getByTestId("cancel-request").click();
    await inState(page, "CANCELLED");
    await expect(page.getByText(words("You cancelled it before it started."))).toBeVisible();
    await expect(page.getByText(words("Nothing was charged"))).toBeVisible();
    await expect(page.getByTestId("again")).toHaveAttribute("href", /template=qlora-finetune&from=/);
    await expectAccessible(page);
    await capture(page, info, "session-cancelled-before-it-starts");
  });

  test("its laptop getting it ready", async ({ page }, info) => {
    await fakeApi(page, api(data.found));
    await signIn(page, "asha", open(data.found));
    await inState(page, "PROVISIONING");
    await expect(page.getByRole("heading", { level: 1 })).toContainText(words("Starting on RTX 4080 Laptop"));
    await expect(page.getByTestId("cancel-request")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-getting-ready");
  });

  test("moved to another host", async ({ page }, info) => {
    await fakeApi(page, api(data.movedLive));
    await signIn(page, "asha", open(data.movedLive));
    await expect(
      page.getByText(
        words(/Moved to another host and resumed from checkpoint \d+\. The lost minutes aren't charged\./),
      ),
    ).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-moved");
  });

  test("with credit running low", async ({ page }, info) => {
    await fakeApi(page, api(data.lowCreditRunning, { "/v1/wallet": { json: data.low.wallet } }));
    await signIn(page, "asha", open(data.lowCreditRunning));
    await expect(page.getByTestId("low-credit")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-low-credit");
  });

  test("when its live updates stop", async ({ page }, info) => {
    await fakeApi(page, api(data.running, { "/v1/sessions/[^/]+/events": { status: 503 } }));
    await signIn(page, "asha", open(data.running));
    await expect(page.getByTestId("stale")).toBeVisible();
    await expect(page.getByTestId("live")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "session-stream-down");
  });

  test("done, with its outputs", async ({ page }, info) => {
    // A service that is offered, so it has "Run again".
    const offered: Session = { ...data.completed, templateId: "qlora-finetune" };
    await fakeApi(page, api(offered));
    await signIn(page, "asha", open(offered));
    await inState(page, "COMPLETED");
    const files = region(page, "outputs-title").locator("li a");
    await expect(files).toHaveCount(data.outputs.files.length);
    await expect(files.first()).toContainText(data.outputs.files[0]!.path);
    // Two files, so one button downloads them all, and each is a row of its own.
    await expect(page.getByTestId("download-all")).toBeVisible();
    await expect(page.getByTestId("again")).toHaveAttribute("href", /from=/);
    await expect(page.getByText(words("Charged"), { exact: true })).toBeVisible();
    // It ran 22 seconds: under a minute, so there's nothing to rate, though a problem can still be reported.
    await expect(rating(page)).toHaveCount(0);
    await expect(page.getByTestId("report")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-completed");
  });

  test("done, as a test job: outputs, and no Run again, since Book doesn't offer it", async ({ page }) => {
    await fakeApi(page, api(data.completed));
    await signIn(page, "asha", open(data.completed));
    await inState(page, "COMPLETED");
    await expect(page.getByTestId("download-all")).toBeVisible();
    await expect(page.getByTestId("again")).toHaveCount(0);
  });

  test("done: rated with one tap, tagged, then a comment added", async ({ page }, info) => {
    // The server answers each rating as it is now, and the screen shows only that: tags left out keep the ones that
    // still go with the stars.
    let current = trust.ratingOpen(data.unreportedSession);
    const good = new Set(["fast", "stable", "started-quickly", "as-described"]);
    const given = (stars: number, comment: string | null, tags: string[] | undefined): typeof current => ({
      ...current,
      stars,
      comment,
      tags: (tags ?? current.tags).filter((tag) => good.has(tag) === stars >= 4),
      ratedAt: data.NOW.toISOString(),
      changedAt: data.NOW.toISOString(),
      rateableUntil: new Date(data.NOW.getTime() + 7 * 24 * 60 * 60_000).toISOString(),
    });
    const posted: unknown[] = [];
    await fakeApi(
      page,
      api(data.unreportedSession, {
        "/v1/sessions/[^/]+/rating": (_call, request) => {
          if (request.method() === "POST") {
            const body = request.postDataJSON() as { stars: number; comment?: string; tags?: string[] };
            posted.push(body);
            current = given(body.stars, body.comment ?? null, body.tags);
          }
          return { json: current };
        },
      }),
    );
    await signIn(page, "asha", open(data.unreportedSession));
    await expect(rating(page)).toHaveAttribute("data-rated", "false");
    await expect(rating(page)).toHaveAttribute("data-state", "open");
    await expectAccessible(page);
    await capture(page, info, "session-rating");

    await star(page, 4).click();
    await expect(rating(page)).toHaveAttribute("data-rated", "true");
    await expect(star(page, 4)).toHaveAttribute("aria-pressed", "true");
    expect(posted).toEqual([{ stars: 4 }]);
    // The good tags, each saved as it's tapped.
    const tag = (name: string) => page.getByTestId("rating-tags").locator(`button[data-tag="${name}"]`);
    await expect(tag("slow")).toHaveCount(0);
    await tag("fast").click();
    await expect(tag("fast")).toHaveAttribute("aria-pressed", "true");
    expect(posted.at(-1)).toEqual({ stars: 4, tags: ["fast"] });
    await tag("started-quickly").click();
    await expect(tag("started-quickly")).toHaveAttribute("aria-pressed", "true");
    expect(posted.at(-1)).toEqual({ stars: 4, tags: ["fast", "started-quickly"] });

    // The comment waits behind its button.
    const comment = page.locator("#rating-comment");
    await expect(comment).toHaveCount(0);
    await page.getByTestId("edit-comment").click();
    await comment.fill("Started in seconds.");
    const save = rating(page).locator('button[type="submit"]');
    await save.click();
    // The button is disabled while the save is on its way too, so being disabled doesn't mean the server has it: wait
    // for the request itself, then for the answer (not busy, and disabled because the comment matches the server's).
    await expect.poll(() => posted.at(-1)).toEqual({ stars: 4, comment: "Started in seconds." });
    await expect(save).not.toHaveAttribute("aria-busy", "true");
    await expect(save).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "session-rating-comment");

    // 2 stars is another tap: the good tags go, the problems and the report come.
    await star(page, 2).click();
    await expect(star(page, 2)).toHaveAttribute("aria-pressed", "true");
    expect(posted.at(-1)).toEqual({ stars: 2, comment: "Started in seconds." });
    await expect(tag("fast")).toHaveCount(0);
    await expect(tag("slow")).toHaveAttribute("aria-pressed", "false");
    await page.getByTestId("rating-report").click();
    await expect(page.getByRole("dialog")).toBeVisible();
  });

  test("Home asks for the latest session's rating, and Not now keeps it away", async ({ page }) => {
    const ended = {
      ...data.unreportedSession,
      state: "COMPLETED",
      startedAt: new Date(data.NOW.getTime() - 3 * 60 * 60_000).toISOString(),
      endedAt: new Date(data.NOW.getTime() - 2 * 60 * 60_000).toISOString(),
    } as Session;
    let current = trust.ratingOpen(ended);
    const dismissed: string[] = [];
    await fakeApi(
      page,
      api(ended, {
        "/v1/sessions": { json: data.sessionsPage([ended]) },
        "/v1/sessions/[^/]+/rating/dismiss": (_call, request) => {
          dismissed.push(request.url());
          current = { ...current, dismissed: true };
          return { json: {} };
        },
        "/v1/sessions/[^/]+/rating": () => ({ json: current }),
      }),
    );
    await signIn(page, "asha", "/");
    const ask = page.getByTestId("rating-ask");
    await expect(ask).toBeVisible();
    await expect(ask.locator('button[value="5"]')).toBeEnabled();
    await expectAccessible(page);
    await page.getByTestId("rating-not-now").click();
    await expect(ask).toHaveCount(0);
    expect(dismissed).toHaveLength(1);
    expect(dismissed[0]).toContain(ended.id);
    // Gone on the next visit too: the server keeps it.
    await page.reload();
    await expect(page.getByTestId("rating-ask")).toHaveCount(0);
  });

  test("done: a rating already given, and one that can't change any more", async ({ page }, info) => {
    await fakeApi(
      page,
      api(data.unreportedSession, {
        "/v1/sessions/[^/]+/rating": { json: trust.ratingGiven(data.unreportedSession) },
      }),
    );
    await signIn(page, "asha", open(data.unreportedSession));
    await expect(rating(page)).toHaveAttribute("data-rated", "true");
    await expect(star(page, 4)).toHaveAttribute("aria-pressed", "true");
    await expect(page.getByTestId("edit-comment")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-rating-given");

    await fakeApi(
      page,
      api(data.unreportedSession, {
        "/v1/sessions/[^/]+/rating": { json: trust.ratingClosed(data.unreportedSession) },
      }),
    );
    await page.reload();
    await expect(rating(page)).toHaveAttribute("data-state", "closed");
    await expect(rating(page)).toHaveAttribute("data-rated", "true");
    await expect(star(page, 5)).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "session-rating-closed");
  });

  test("done: a problem reported from a sheet, and where it stands", async ({ page }, info) => {
    let sent: unknown = null;
    let key: string | null = null;
    await fakeApi(
      page,
      api(data.unreportedSession, {
        "/v1/disputes": (_call, request) => {
          if (request.method() === "POST") {
            sent = request.postDataJSON();
            key = request.headers()["idempotency-key"] ?? null;
            return { json: trust.disputeOpen(data.unreportedSession), status: 201 };
          }
          return { json: trust.disputesPage(sent ? [trust.disputeOpen(data.unreportedSession)] : []) };
        },
      }),
    );
    await signIn(page, "asha", open(data.unreportedSession));
    await page.getByTestId("report").click();
    const sheet = page.getByRole("dialog");
    // What we promise, word for word.
    await expect(sheet).toContainText(words("We'll reply within 2 days."));
    const send = sheet.locator('button[type="submit"]');
    await expect(send).toBeDisabled();
    await sheet.locator('button[value="wrong_output"]').click();
    await sheet.getByRole("textbox").fill("The adapter file is empty.");
    await expectAccessible(page);
    await capture(page, info, "session-report-sheet");
    await send.click();
    await expect(sheet.getByTestId("done")).toBeVisible();
    await expect(sheet).toContainText(words("We'll reply within 2 days."));
    expect(sent).toEqual({
      sessionId: data.unreportedSession.id,
      reason: "wrong_output",
      details: "The adapter file is empty.",
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    await expectAccessible(page);
    await sheet.getByTestId("done").click();
    const row = linkTo(page, "/account/reports/");
    await expect(row).toBeVisible();
    await expect(row).toContainText(words("We'll reply within 2 days."));
    await expectAccessible(page);
    await capture(page, info, "session-report-open");
  });

  test("done: a report that was refunded", async ({ page }, info) => {
    await fakeApi(
      page,
      api(data.reportedSession, {
        "/v1/sessions/[^/]+/rating": { json: trust.ratingOpen(data.reportedSession) },
        "/v1/disputes": { json: trust.disputesPage([trust.disputeRefunded]) },
      }),
    );
    await signIn(page, "ravi", open(data.reportedSession));
    const row = linkTo(page, "/account/reports/");
    await expect(row).toContainText(words("Report resolved: ₹1.00 refunded"));
    await expect(row).toContainText(trust.disputeRefunded.resolutionReason!);
    // The charge is net of the refund: 30 minutes at 10 paise, less 100 paise.
    await expect(page.getByText(words("₹2.00")).first()).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-report-refunded");
  });

  test("a report can be sent for a session that failed, with nothing to rate", async ({ page }, info) => {
    await fakeApi(page, api(data.failed));
    await signIn(page, "asha", open(data.failed));
    await inState(page, "FAILED");
    await expect(page.getByTestId("report")).toBeVisible();
    await expect(rating(page)).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "session-failed-report");
  });

  test("a session cancelled before it ran has nothing to rate or report", async ({ page }) => {
    await fakeApi(page, api(data.cancelled));
    await signIn(page, "asha", open(data.cancelled));
    await inState(page, "CANCELLED");
    await expect(page.getByTestId("report")).toHaveCount(0);
    await expect(rating(page)).toHaveCount(0);
  });

  test("failed, with why in plain words", async ({ page }, info) => {
    await fakeApi(page, api(data.failed));
    await signIn(page, "asha", open(data.failed));
    await inState(page, "FAILED");
    // Why, in plain words: the words are what this test is for.
    await expect(page.getByText(words("The job ran out of memory."))).toBeVisible();
    await expect(page.getByTestId("again")).toHaveAttribute("href", /from=/);
    await expectAccessible(page);
    await capture(page, info, "session-failed");
  });

  test("when no GPU took it", async ({ page }, info) => {
    await fakeApi(page, api(data.noHostFree));
    await signIn(page, "asha", open(data.noHostFree));
    await inState(page, "NO_HOST_FREE");
    await expect(page.getByText(words("Nothing was charged"))).toBeVisible();
    await expect(page.getByTestId("again")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-no-host");
  });

  test("cancelled before it started", async ({ page }, info) => {
    await fakeApi(page, api(data.cancelled));
    await signIn(page, "asha", open(data.cancelled));
    await inState(page, "CANCELLED");
    await expect(page.getByText(words("You cancelled it before it started."))).toBeVisible();
    await expect(page.getByText(words("Nothing was charged"))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-cancelled");
  });

  test("while loading", async ({ page }, info) => {
    await fakeApi(
      page,
      api(data.running, { "/v1/sessions/[^/]+": "hold", "/v1/sessions/[^/]+/events": "hold" }),
    );
    await signIn(page, "asha", open(data.running));
    await expect(page.getByTestId("loading")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-loading");
  });

  test("not found", async ({ page }, info) => {
    await fakeApi(
      page,
      api(data.running, {
        "/v1/sessions/[^/]+/events": { status: 404 },
        "/v1/sessions/[^/]+": { status: 404 },
      }),
    );
    await signIn(page, "asha", "/session/?id=01a11300-0000-7000-8000-00000000dead");
    await expect(page.getByTestId("error")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "session-not-found");
  });
});

test.describe("all sessions", () => {
  const list = (overrides: Record<string, Answer> = {}) =>
    api(data.running, {
      "/v1/sessions": (_call, request) => {
        const url = new URL(request.url());
        return {
          json: data.sessionsPage(data.asha.sessions, {
            active: url.searchParams.get("active") === "true",
            cursor: url.searchParams.get("cursor"),
          }),
        };
      },
      ...overrides,
    });

  test("active", async ({ page }, info) => {
    await fakeApi(page, list());
    await signIn(page, "asha", "/sessions/");
    const row = linkTo(page, `/session/?id=${data.running.id}`).filter({ visible: true }).first();
    await expect(row).toBeVisible();
    await expect(row.locator("[data-state]")).toHaveAttribute("data-state", "RUNNING");
    await expectAccessible(page);
    await capture(page, info, "sessions-active");
  });

  test("ended, a page at a time", async ({ page }, info) => {
    await fakeApi(page, list());
    await signIn(page, "asha", "/sessions/?show=ended");
    const more = page.getByTestId("show-more");
    await expect(more).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "sessions-ended");
    await more.click();
    await expect(more).toHaveCount(0);
    await expect(page.locator("main li")).toHaveCount(data.asha.sessions.length - 1);
  });

  test("with nothing running", async ({ page }, info) => {
    await fakeApi(page, list({ "/v1/sessions": { json: { sessions: [], nextCursor: null } } }));
    await signIn(page, "asha", "/sessions/");
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "sessions-empty");
  });

  test("while loading", async ({ page }, info) => {
    await fakeApi(page, list({ "/v1/sessions": "hold" }));
    await signIn(page, "asha", "/sessions/");
    await expect(page.getByTestId("loading")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "sessions-loading");
  });

  test("when they can't load", async ({ page }, info) => {
    await fakeApi(page, list({ "/v1/sessions": { status: 503 } }));
    await signIn(page, "asha", "/sessions/");
    await expect(page.getByTestId("error")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "sessions-error");
  });
});
