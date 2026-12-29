import type { Page, Request } from "@playwright/test";
import { appendFileSync } from "node:fs";
import { checkoutStub } from "../fixtures-credit";
import { API, STORAGE, type Answer } from "../support";
import { requestFaults, successOf } from "./contract";

/**
 * A page under the sweep: everything that goes wrong on it while it's pressed, and what a press did. Nothing here fails a
 * test by itself: problems are collected and the spec fails with the whole list, so one run finds everything there is.
 */
export type Kind =
  | "console error"
  | "bad request"
  | "failed request"
  | "dead link"
  | "dead button"
  | "disabled without a reason"
  | "form"
  | "back"
  | "dialog"
  | "layout"
  | "words"
  | "accessibility"
  | "not finished";
export type Problem = { kind: Kind; what: string; detail: string };

/** Where the page was before a press. */
export interface Mark {
  mutations: number;
  requests: number;
  acted: number;
  url: string;
}

declare global {
  interface Window {
    __sweep: { mutations: number; acted: number };
  }
}

/** Counts changes to the page, and what a press can do that changes nothing on it: copy, scroll, print, keep a setting. */
function instrument(): void {
  const seen = { mutations: 0, acted: 0 };
  window.__sweep = seen;
  new MutationObserver((changes) => {
    seen.mutations += changes.filter((change) => change.attributeName !== "data-sweep").length;
  }).observe(document, { subtree: true, childList: true, attributes: true, characterData: true });
  const note = () => {
    seen.acted += 1;
  };
  window.print = note;
  addEventListener("scroll", note, { capture: true, passive: true });
  Object.defineProperty(navigator, "clipboard", {
    value: {
      writeText: () => {
        note();
        return Promise.resolve();
      },
    },
  });
  addEventListener("storage", note);
  // A popover opening or closing changes nothing the observer sees.
  addEventListener("toggle", note, { capture: true });
}

export class Swept {
  readonly page: Page;
  readonly problems: Problem[] = [];
  /** The reads answered by the contract's sample, as no fixture has them. */
  readonly samples = new Set<string>();
  pressed = 0;
  private now = "opening the page";
  /** What never went quiet, and on what it was waiting: why a page is slow to sweep. */
  readonly restless: string[] = [];
  /** Called whenever what a press opened has been drawn: the pseudo-languages read it. */
  onDrawn: () => Promise<void> = () => Promise.resolve();
  /** Whether a dropped request is what this state is about. */
  failing = false;
  /** Whether the API refuses whatever it's sent: a form then says so, and that's all it can do. */
  refusing = false;
  private readonly pending = new Set<Request>();
  private readonly told = new Set<string>();
  private requests = 0;

  constructor(page: Page) {
    this.page = page;
  }

  /** What's being pressed, for a problem that shows up while it is; each is a line of the run's own log, with its time. */
  get doing(): string {
    return this.now;
  }
  set doing(what: string) {
    this.now = what;
    const at = new Date().toISOString().slice(11, 23);
    appendFileSync(`${process.env.SWEEP_DIR}/live-${process.pid}.log`, `${at} ${this.page.url()} ${what}\n`);
  }

  tell(kind: Kind, what: string, detail = ""): void {
    const key = `${kind}|${what}`;
    if (!this.told.has(key)) {
      this.told.add(key);
      this.problems.push({ kind, what, detail });
    }
  }

  async start(): Promise<void> {
    const { page } = this;
    const api = new URL(API).origin;
    await page.addInitScript(instrument);
    // The website's pages cross-fade by the stylesheet alone, and a browser that drops a fade says so: leaving for
    // something that isn't one of our pages (security.txt), or when it finds its window another size halfway (seen on CI's
    // phone browser, on a page no wider than the phone). Nothing is lost but the fade, and no code of ours started it.
    const droppedFade = (text: string) =>
      (/ViewTransition opt-in disabled/.test(text) && /security\.txt/.test(this.doing)) ||
      /Transition was aborted because of invalid state\. Viewport size changed/.test(text);
    page.on("console", (message) => {
      const text = message.text();
      if (droppedFade(text)) {
        return;
      }
      // "Failed to load resource" is the browser's own line for a refused request: the request itself is judged below.
      if (message.type() === "error" && !text.startsWith("Failed to load resource")) {
        this.tell("console error", text.slice(0, 400), this.doing);
      }
    });
    page.on("pageerror", (error) => {
      if (!droppedFade(error.message)) {
        this.tell("console error", error.message.slice(0, 400), this.doing);
      }
    });
    page.on("request", (request) => {
      this.requests += 1;
      const url = new URL(request.url());
      // A new page leaves the old one's requests behind, and Chromium doesn't always say what became of one the fake
      // API was answering as the page was left.
      if (request.isNavigationRequest() && request.frame() === page.mainFrame()) {
        this.pending.clear();
      }
      // A live stream stays open for as long as the page is, and a preloaded script is never said to have finished.
      if (/fetch|xhr|document/.test(request.resourceType()) && !/\/(stream|events)$/.test(url.pathname)) {
        this.pending.add(request);
      }
      if (url.origin === api && request.method() !== "OPTIONS") {
        for (const fault of requestFaults(request)) {
          this.tell("bad request", `${request.method()} ${url.pathname}: ${fault}`, this.doing);
        }
      }
    });
    page.on("requestfinished", (request) => this.pending.delete(request));
    page.on("requestfailed", (request) => {
      this.pending.delete(request);
      const why = request.failure()?.errorText ?? "";
      // Leaving a page drops what it was still asking for.
      if (!this.failing && !/ERR_ABORTED|cancelled|NS_BINDING_ABORTED/i.test(why)) {
        this.tell("failed request", `${request.method()} ${request.url()}: ${why}`, this.doing);
      }
    });
    page.on("response", (response) => {
      if (response.status() >= 400 && new URL(response.url()).origin !== api) {
        this.tell("failed request", `${response.status()} ${response.url()}`, this.doing);
      }
    });
  }

  /** The page has stopped changing and asking: what a person would call loaded. */
  async settle(atMost = 3000, atLeast = 80): Promise<void> {
    const until = Date.now() + atMost;
    await this.page.waitForTimeout(atLeast);
    let before = -1;
    let quiet = 0;
    while (Date.now() < until && quiet < 2) {
      const now = await this.page.evaluate(() => window.__sweep.mutations).catch(() => -2);
      quiet = now === before && this.pending.size === 0 ? quiet + 1 : 0;
      before = now;
      await this.page.waitForTimeout(60);
    }
    if (quiet < 2) {
      const asked = [...this.pending].map((request) => new URL(request.url()).pathname);
      this.restless.push(`${this.doing}: ${asked.length > 0 ? asked.join(", ") : "still changing"}`);
    }
  }

  async mark(): Promise<Mark> {
    const seen = await this.page.evaluate(() => ({ ...window.__sweep }));
    return { ...seen, requests: this.requests, url: this.page.url() };
  }

  /** Whether anything at all has happened since `before`, and whether the address changed. */
  async since(before: Mark): Promise<{ any: boolean; moved: boolean }> {
    const moved = this.page.url() !== before.url;
    const seen = await this.page.evaluate(() => ({ ...window.__sweep })).catch(() => null);
    const any =
      moved ||
      seen === null ||
      seen.mutations !== before.mutations ||
      seen.acted !== before.acted ||
      this.requests !== before.requests;
    return { any, moved };
  }
}

type Given = Exclude<Answer, (...args: never[]) => unknown>;

/**
 * A site's fixtures, answering every write by the contract as well, and any read no fixture has with the contract's own
 * sample, so no tab or panel is left half drawn for want of one.
 */
export function pressable(swept: Swept, reads: Record<string, Answer>): Record<string, Answer> {
  const withWrites = (answer: Answer): Answer => {
    if (typeof answer === "function") {
      return answer;
    }
    const given: Given = answer;
    // A state whose whole point is that the API refuses, or never answers, does so for writes too.
    const refuses = given === "hold" || ("status" in given && !("json" in given) && given.status >= 500);
    return (_call, request) => (request.method() === "GET" || refuses ? given : successOf(request, reads));
  };
  return {
    ...Object.fromEntries(Object.entries(reads).map(([pattern, answer]) => [pattern, withWrites(answer)])),
    "/.*": (_call, request) => {
      if (request.method() === "GET") {
        swept.samples.add(new URL(request.url()).pathname);
      }
      return successOf(request, reads);
    },
  };
}

/** Razorpay's Checkout, paid at once. */
export async function answerCheckout(page: Page): Promise<void> {
  await page.route("**/checkout.js", (route) =>
    route.fulfill({ contentType: "text/javascript", body: checkoutStub("paid") }),
  );
}

/** Storage answers an upload's part with its ETag and a download with a file, as MinIO does. */
export async function answerStorage(page: Page): Promise<void> {
  await page.route(`${STORAGE}/**`, (route) => {
    const method = route.request().method();
    return route.fulfill({
      status: method === "OPTIONS" ? 204 : 200,
      body: method === "GET" ? "a file" : "",
      headers: {
        "Access-Control-Allow-Origin": route.request().headers().origin ?? "*",
        "Access-Control-Allow-Methods": "PUT, GET",
        "Access-Control-Allow-Headers": "content-type",
        "Access-Control-Expose-Headers": "ETag",
        ETag: '"part"',
      },
    });
  });
}
