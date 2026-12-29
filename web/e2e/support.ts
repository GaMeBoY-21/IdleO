import { secrets } from "./fixtures";
import { WORDS } from "../src/features/admin/word-list";
import AxeBuilder from "@axe-core/playwright";
import {
  expect,
  type Locator,
  type Page,
  type Request as PlaywrightRequest,
  type Route,
  type TestInfo,
} from "@playwright/test";
import { appendFileSync, copyFileSync, mkdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { review, siteOf } from "./ui-review-capture";

/** Whether this Playwright project is a phone: the laptop layout starts at 1200 px (web/DESIGN.md "The six patterns"). */
export const onPhone = (info: TestInfo): boolean => info.project.name.includes("phone");

export const API = process.env.API_URL ?? "http://localhost:8080";
/** Storage's origin: the stack's (LOCAL_STORAGE_PORT, when it is moved off its usual port) or the usual one. */
export const STORAGE = `http://localhost:${process.env.LOCAL_STORAGE_PORT ?? "9100"}`;

/**
 * Words whose wording is the point of a check: legal and money text, the data a screen must show (a GPU, a name, an
 * amount), or a message whose words are what's tested. Every other check finds by role, by `data-testid` or by where a
 * link goes (eslint-rules/no-copy-locators.js), so a copy change or a translation never breaks a test.
 */
export const words = <T extends string | RegExp>(text: T): T => text;

/** A section, found by the id of the heading that names it (`aria-labelledby`), which no copy change moves. */
export const region = (scope: Page | Locator, labelledBy: string): Locator =>
  scope.locator(`[aria-labelledby="${labelledBy}"]`);

/**
 * Opens every fold (`details`) whose contents are already in the page, as a person would before using them: a closed one's
 * controls have a size to `getBoundingClientRect` but can't be seen, reached by Tab or pressed. A menu that drops over the
 * page is left shut.
 */
export const openFolds = (page: Page): Promise<void> =>
  page.evaluate(() => {
    for (const fold of document.querySelectorAll<HTMLDetailsElement>("details:not([open])")) {
      const inside = fold.querySelector(":scope > :not(summary)");
      if (inside && getComputedStyle(inside).position !== "absolute") {
        fold.open = true;
      }
    }
  });

/** A link, found by where it goes: the whole address as the page writes it. */
export const linkTo = (scope: Page | Locator, href: string): Locator => scope.locator(`a[href="${href}"]`);

/** An admin console table, found by its name (`data-table`: its list's, or one of its own), never its caption. */
export const adminTable = (scope: Page | Locator, name: string): Locator =>
  scope.locator(`[data-table="${name}"] table`);

/** Types what an action that can't be undone asks for, as the sheet shows it. */
export async function typeToConfirm(sheet: Locator): Promise<void> {
  const toType = await sheet.getByTestId("to-type").textContent();
  await sheet.getByTestId("typed").fill(toType!);
}

const MAIL_API = process.env.E2E_MAIL_API ?? "http://localhost:8025/api/v1";
/** The codes fakeApi's own sign-in sends: any six digits. */
const FAKE_CODE = "123456";
const faked = new WeakSet<Page>();

/** The code in the newest email to this address (Mailpit's API), or fakeApi's own where the API is faked. */
export async function emailedCode(page: Page, address: string): Promise<string> {
  if (faked.has(page)) {
    return FAKE_CODE;
  }
  let code = "";
  await expect(async () => {
    const list = (await (
      await page.request.get(`${MAIL_API}/search?query=${encodeURIComponent(`to:"${address}"`)}&limit=20`)
    ).json()) as { messages: { Subject: string }[] };
    code = list.messages.map(({ Subject }) => /^(\d{6}) /.exec(Subject)?.[1]).find((found) => found) ?? "";
    expect(code).not.toBe("");
  }).toPass({ timeout: 20_000 });
  return code;
}

/**
 * On a sign-in screen, signs in with the code sent to this address (ADR 0084): "Email me a code instead" where a password
 * is offered first, the form's own button where it isn't. A new account is then asked for a password, which is skipped.
 */
export async function signInByCode(page: Page, address: string, { skip = true } = {}): Promise<void> {
  const form = page.getByTestId("email-form");
  await form.locator('[name="email"]').fill(address);
  const instead = form.getByTestId("code-instead");
  await ((await instead.count()) > 0 ? instead : form.locator('button[type="submit"]')).click();
  const typed = page.getByTestId("code-form");
  await expect(typed).toBeVisible();
  await typed.locator('[name="code"]').fill(await emailedCode(page, address));
  await typed.locator('button[type="submit"]').click();
  const choose = page.getByTestId("skip-password");
  if (skip) {
    await expect(async () => {
      if (await choose.isVisible()) {
        await choose.click();
      }
      expect(new URL(page.url()).pathname.startsWith("/sign-in")).toBe(false);
    }).toPass({ timeout: 30_000 });
  }
}

/** Signs in through the web app's own sign-in screen, as an invented @example.com user (the local adapter). */
export async function signIn(page: Page, user: string, path = "/", origin = ""): Promise<void> {
  recordAdminWrites(page);
  // `origin`: another site's address (e2e/sites.ts), whose sign-in is its own (ADR 0058); the baseURL's by default.
  await page.goto(`${origin}/sign-in/`);
  await signInByCode(page, `${user}@example.com`);
  await page.waitForURL((url) => !url.pathname.startsWith("/sign-in"));
  if (new URL(page.url()).pathname === "/username/") {
    await chooseUsername(page, user);
  }
  if (path !== "/" || new URL(page.url()).pathname !== "/") {
    await page.goto(`${origin}${path}`);
  }
}

/**
 * The first sign-in's username step (ADR 0077), for an account the stack hasn't named: the sign-in name made into a
 * username, with a few letters of its own so a run beside an older one doesn't find it taken.
 */
export async function chooseUsername(page: Page, user: string): Promise<void> {
  const own = Math.random().toString(36).slice(2, 6).replace(/\d/g, "x");
  // Its digits as letters: a run's own number can read as a phone number, which no username may hold.
  const name = `${user
    .toLowerCase()
    .replace(/\d/g, (digit) => "ghijklmnop".charAt(Number(digit)))
    .replace(/[^a-z]+/g, "_")
    .replace(/^_/, "")
    .slice(0, 14)}_${own}`;
  await page.getByTestId("username").fill(name);
  await expect(page.getByTestId("username-free")).toContainText(name);
  await page.getByTestId("use-this-username").click();
  await page.waitForURL((url) => url.pathname !== "/username/");
}

/** How the fake API answers one path: data, a status with a problem detail, or nothing (held, to show loading). */
export type Answer =
  | { json: unknown; status?: number; etag?: string }
  | { status: number; problem?: string; errors?: { field: string; detail: string }[] }
  | { events: string }
  | "hold"
  | ((
      call: number,
      request: PlaywrightRequest,
    ) =>
      | { json: unknown; status?: number; etag?: string }
      | { status: number; problem?: string }
      | { events: string }
      | "hold");

/** Answers the API from fixtures: the first route whose path matches wins; anything else is a 404 problem. */
export async function fakeApi(
  page: Page,
  routes: Record<string, Answer>,
  { delayMs = 0 } = {},
): Promise<void> {
  const calls = new Map<string, number>();
  faked.add(page);
  // Every signed-in screen's bell asks for the person's notifications: an empty list unless a test gives another.
  routes = {
    // Account asks what the person lets the other side of a conversation see, and the frame says the app is in use
    // (ADR 0082).
    ...("/v1/messages/preferences" in routes
      ? {}
      : { "/v1/messages/preferences": { json: { seenTicks: true, showOnline: true } } }),
    ...("/v1/messages/active" in routes ? {} : { "/v1/messages/active": { status: 204 } }),
    ...("/v1/notifications" in routes
      ? {}
      : { "/v1/notifications": { json: { items: [], nextCursor: null, unread: 0 } } }),
    // Signing in by a code (ADR 0084): one is sent, and any six digits are right.
    ...("/v1/public/email-codes" in routes
      ? {}
      : {
          "/v1/public/email-codes": {
            status: 201,
            json: {
              id: "01a11300-0000-7000-8000-0000000000c0",
              expiresAt: "2026-10-20T10:10:00Z",
              againAt: "2026-10-20T10:00:30Z",
            },
          },
        }),
    ...("/v1/public/email-codes/[^/]+/confirm" in routes
      ? {}
      : { "/v1/public/email-codes/[^/]+/confirm": { json: { linkCode: "fixture-code" } } }),
    // The booking form asks for the names of the person's secrets when Advanced is opened (ADR 0088).
    ...("/v1/secrets" in routes ? {} : { "/v1/secrets": { json: secrets() } }),
    // The console's bell has a list of its own.
    ...("/admin/v1/notifications" in routes
      ? {}
      : { "/admin/v1/notifications": { json: { items: [], nextCursor: null, unread: 0 } } }),
    // And the frame asks what's paused (ADR 0056): nothing, unless a test says otherwise.
    ...("/v1/public/status" in routes
      ? {}
      : { "/v1/public/status": { json: { maintenance: false, paused: [], held: [] } } }),
    // And every table of the console asks how this admin arranged it (ADR 0057), and what it can do in bulk.
    ...("/admin/v1/table-settings" in routes
      ? {}
      : {
          "/admin/v1/table-settings": { json: { tables: {} } },
          "/admin/v1/table-settings/[^/]+": { json: {} },
        }),
    ...("/admin/v1/queue/bulk/lists" in routes
      ? {}
      : {
          "/admin/v1/queue/bulk/lists": {
            json: {
              lists: [
                {
                  list: "inbox",
                  actions: ["assign", "tag", "priority", "close", "macro", "warn"],
                  why: null,
                },
                { list: "users", actions: ["tag", "warn"], why: null },
                { list: "payments", actions: ["tag"], why: null },
              ],
            },
          },
        }),
    ...routes,
  };
  const respond = async (route: Route) => {
    if (delayMs > 0) {
      await new Promise((resolve) => setTimeout(resolve, delayMs));
    }
    const url = new URL(route.request().url());
    const origin = route.request().headers().origin ?? "http://localhost:3000";
    const cors = () => ({
      "Access-Control-Allow-Origin": origin,
      "Access-Control-Allow-Headers": "authorization,content-type,idempotency-key,accept,admin-session",
      "Access-Control-Allow-Methods": "GET,POST,PUT,PATCH,DELETE",
      "Access-Control-Expose-Headers": "ETag, Location",
    });
    if (route.request().method() === "OPTIONS") {
      await route.fulfill({ status: 204, headers: cors() });
      return;
    }
    const key = Object.keys(routes).find((pattern) => new RegExp(`^${pattern}$`).test(url.pathname));
    let answer: Answer | undefined = key ? routes[key] : undefined;
    if (answer === "hold") {
      return;
    }
    if (typeof answer === "function") {
      const call = (calls.get(key!) ?? 0) + 1;
      calls.set(key!, call);
      answer = answer(call, route.request());
      if (answer === "hold") {
        return;
      }
    }
    if (answer && "json" in answer) {
      await route.fulfill({
        status: answer.status ?? 200,
        json: answer.json,
        headers: { ...cors(), ...(answer.etag ? { ETag: answer.etag } : {}) },
      });
    } else if (answer && "events" in answer) {
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: answer.events,
        headers: cors(),
      });
    } else {
      const status = answer && "status" in answer ? answer.status : 404;
      const problem =
        answer && "problem" in answer ? answer.problem : status === 404 ? "not-found" : undefined;
      await route.fulfill({
        status,
        contentType: "application/problem+json",
        body: JSON.stringify({
          ...(problem ? { type: `/problems/${problem}` } : {}),
          status,
          title: "Error",
          detail: "A fixture error.",
          ...(answer && "errors" in answer ? { errors: answer.errors } : {}),
        }),
        headers: cors(),
      });
    }
  };
  // The app's API and the admin console's (ADR 0027), on the same origin.
  await page.route(`${API}/v1/**`, respond);
  await page.route(`${API}/admin/v1/**`, respond);
}

/**
 * Answers storage's part uploads (the presigned PUTs to MinIO) with an ETag, as MinIO does; `delayMs` slows each
 * part so progress can be seen, and `hold` keeps them waiting.
 */
export async function fakeStorage(page: Page, { delayMs = 0, hold = false } = {}): Promise<void> {
  await page.route(`${STORAGE}/**`, async (route) => {
    const cors = {
      "Access-Control-Allow-Origin": route.request().headers().origin ?? "http://localhost:3000",
      "Access-Control-Allow-Methods": "PUT",
      "Access-Control-Allow-Headers": "content-type",
      "Access-Control-Expose-Headers": "ETag",
    };
    if (route.request().method() === "OPTIONS") {
      await route.fulfill({ status: 204, headers: cors });
      return;
    }
    if (hold) {
      return;
    }
    if (delayMs > 0) {
      await new Promise((resolve) => setTimeout(resolve, delayMs));
    }
    await route.fulfill({
      status: 200,
      headers: { ...cors, ETag: `"${route.request().url().split("/").pop()}"` },
    });
  });
}

/**
 * Fails the test on any console error or uncaught exception: hydration mismatches and uncaught errors show here; a
 * failed fixture request is expected in the error states.
 */
export function watchConsole(page: Page, leaving?: RegExp): () => void {
  const errors: string[] = [];
  // Playwright loads a helper of its own into every worker in Firefox, and says so when the page is left while it's
  // still loading (the home page's planet has a worker). No script of ours is in that message.
  const playwrightsOwn = /NS_BINDING_ABORTED.*chrome:\/\/juggler\//;
  page.on("console", (message) => {
    const text = message.text();
    if (
      message.type() === "error" &&
      !text.startsWith("Failed to load resource") &&
      !playwrightsOwn.test(text) &&
      !leaving?.test(text)
    ) {
      errors.push(message.text());
    }
  });
  page.on("pageerror", (error) => {
    if (!leaving?.test(error.message)) {
      errors.push(error.message);
    }
  });
  return () => expect(errors, "console errors").toEqual([]);
}

/** Zero axe violations, WCAG 2.2 A and AA (ADR 0018). */
export async function expectAccessible(page: Page): Promise<void> {
  // The UI review runs axe itself on every page's full state and reports, so a violation at a width the specs don't
  // gate doesn't stop the pictures after it (e2e/ui-review.ts).
  if (process.env.UI_REVIEW_DIR) {
    return;
  }
  // Read from the top, as the screen opens: a click lower down leaves the page scrolled, a control half under the
  // sticky top bar, and axe counts a covered control as a small target, though a person scrolls.
  await page.evaluate(() => {
    if (window.scrollY > 0) {
      window.scrollTo(0, 0);
    }
  });
  // Contrast is measured on the settled screen, not halfway through a fade-in. Two frames first, so an animation
  // that something just opened has started, and is waited for, rather than missed.
  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))),
  );
  await page.waitForFunction(() =>
    document
      .getAnimations()
      .every(
        (animation) =>
          animation.effect?.getTiming().iterations === Infinity || animation.playState !== "running",
      ),
  );
  const results = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"])
    .analyze();
  expect(
    results.violations.map(
      (violation) => `${violation.id}: ${violation.nodes.map((node) => node.target).join(", ")}`,
    ),
  ).toEqual([]);
}

const FULL_PAGE_STYLE = fileURLToPath(new URL("full-page.css", import.meta.url));

/** Records every layout shift the page makes, from its first paint (web/DESIGN.md "Motion": CLS 0). */
export async function recordLayoutShifts(
  page: Page,
): Promise<() => Promise<{ total: number; sources: string[] }>> {
  await page.addInitScript(() => {
    const shifts: { value: number; sources: string[] }[] = [];
    (window as unknown as { __shifts: typeof shifts }).__shifts = shifts;
    new PerformanceObserver((list) => {
      for (const entry of list.getEntries() as unknown as {
        value: number;
        hadRecentInput: boolean;
        sources?: { node?: Node | null; previousRect: DOMRectReadOnly; currentRect: DOMRectReadOnly }[];
      }[]) {
        if (!entry.hadRecentInput) {
          shifts.push({
            value: entry.value,
            sources: (entry.sources ?? []).map((source) => {
              const what =
                source.node instanceof Element
                  ? source.node.outerHTML.slice(0, 90)
                  : source.node?.nodeName === "#text"
                    ? `#text "${(source.node.textContent ?? "").slice(0, 40)}" in <${source.node.parentElement?.tagName.toLowerCase()} class="${(source.node.parentElement?.className ?? "").slice(0, 50)}">`
                    : String(source.node?.nodeName);
              const rect = (r: DOMRectReadOnly) =>
                `${Math.round(r.x)},${Math.round(r.y)} ${Math.round(r.width)}x${Math.round(r.height)}`;
              return `${what} [${rect(source.previousRect)} -> ${rect(source.currentRect)}]`;
            }),
          });
        }
      }
    }).observe({ type: "layout-shift", buffered: true });
  });
  return () =>
    page.evaluate(() => {
      const shifts = (window as unknown as { __shifts: { value: number; sources: string[] }[] }).__shifts;
      return {
        total: shifts.reduce((sum, shift) => sum + shift.value, 0),
        sources: shifts.flatMap((shift) => shift.sources),
      };
    });
}

/** The screen as it is now: compared with its visual baseline, and pictured for the UI review when it runs. */
export async function capture(page: Page, testInfo: TestInfo, name: string): Promise<void> {
  await page.evaluate(() => document.fonts.ready);
  // No screen is cramped or broken at either size (web/DESIGN.md): nothing scrolls sideways.
  // Against the device's width as well as the window's: a phone widens its layout to fit what overflows, so the
  // window alone would hide it.
  const width = Math.min(
    page.viewportSize()?.width ?? Infinity,
    await page.evaluate(() => window.innerWidth),
  );
  const overflow = await page.evaluate((fits) => document.documentElement.scrollWidth - fits, width);
  // The UI review (e2e/ui-review.ts) pictures every state at five widths and reports what's wrong rather than stopping.
  if (process.env.UI_REVIEW_DIR) {
    const url = new URL(page.url());
    await review(page, testInfo, {
      site: siteOf(page.url()),
      screen: url.pathname,
      path: `${url.pathname}${url.search}`,
      state: name,
    });
    return;
  }
  expect(overflow, `${name} scrolls sideways by ${overflow} px`).toBeLessThanOrEqual(0);
  // Comparing with visual baselines is off while the redesign settles (the product owner, Oct 8): the screens are checked by
  // hand. VISUAL_COMPARE=1 turns it back on; axe, the overflow check and layout shift run either way.
  if (process.env.VISUAL_COMPARE === "1" && !process.env.SKIP_VISUAL) {
    await expect(page).toHaveScreenshot(`${name}.png`, { fullPage: true, stylePath: FULL_PAGE_STYLE });
  }
}

/** Keeps a page's recording in the review gallery, as `<name>.webm`. */
export async function keep(page: Page, name: string): Promise<void> {
  await page.close();
  const gallery = process.env.GALLERY_DIR!;
  mkdirSync(gallery, { recursive: true });
  copyFileSync(await page.video()!.path(), `${gallery}/${name}.webm`);
}

/** A pause in a recording, so a viewer can see what happened. */
export const slowly = (page: Page, ms = 900) => page.waitForTimeout(ms);

/** An event stream that sends one snapshot of the session, then closes. */
export const snapshot = (session: unknown) => ({
  events: `event: session\ndata: ${JSON.stringify(session)}\n\n`,
});

/**
 * What's written on the page that looks like a code and not words: SHOUTING_CASE, snake_case and words all in capitals,
 * read from the text itself, so a heading the styles put in capitals doesn't count. An id with digits in it is a real id.
 */
export async function codesShown(page: Page): Promise<string[]> {
  const text = await page
    .locator("main")
    .first()
    .evaluate((main) => {
      const walker = document.createTreeWalker(main, NodeFilter.SHOW_TEXT);
      const found: string[] = [];
      while (walker.nextNode()) {
        // What the page marks as never translated (a username, an id) is data, not a missing word.
        if (!walker.currentNode.parentElement?.closest('[translate="no"]')) {
          found.push(walker.currentNode.textContent ?? "");
        }
      }
      return found.join(" ");
    });
  const states = new Set(Object.keys(WORDS).filter((code) => code === code.toUpperCase()));
  return [...new Set(text.match(/\b[A-Z][A-Z_]+[A-Z]\b|\b[a-z]+(?:_[a-z]+)+\b/g) ?? [])].filter(
    (code) => code.includes("_") || states.has(code),
  );
}

const WRITES_FOLDER =
  process.env.ADMIN_WRITES_DIR ?? fileURLToPath(new URL("../admin-writes/", import.meta.url));
const recording = new WeakSet<Page>();

/**
 * Notes every admin write a browser test makes from the screen (ADR 0057), for scripts/admin-ui-coverage.ts, which fails
 * on any write in the permission matrix that no test has pressed. Only what the page itself sends counts.
 */
function recordAdminWrites(page: Page): void {
  if (recording.has(page)) {
    return;
  }
  recording.add(page);
  page.on("request", (request) => {
    const url = new URL(request.url());
    const method = request.method();
    if (url.pathname.startsWith("/admin/v1/") && ["POST", "PUT", "DELETE", "PATCH"].includes(method)) {
      mkdirSync(WRITES_FOLDER, { recursive: true });
      appendFileSync(
        `${WRITES_FOLDER}/${process.pid}.jsonl`,
        `${JSON.stringify({ method, path: url.pathname })}\n`,
      );
    }
  });
}
