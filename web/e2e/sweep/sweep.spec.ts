import { expect, test, type Page, type TestInfo } from "@playwright/test";
import { createHash } from "node:crypto";
import { appendFileSync, mkdirSync } from "node:fs";
import * as data from "../fixtures";
import { ORIGIN, SETTLE, type Place, type State } from "../places";
import { loadServices, workedExamples } from "../../scripts/site/catalog";
import { API, fakeApi, signIn } from "../support";
import { audit } from "../ui-audit";
import { operationOf } from "./contract";
import { overlaps } from "./layout";
import { answerCheckout, answerStorage, pressable, Swept } from "./page";
import { pressEverything, SOMETHING } from "./press";
import { Given, untranslated } from "./untranslated";
import { apiIn, EVERY_PLACE, FIRST_STEPS, statesOf, type SweepState } from "./states";

/**
 * The sweep (web/README.md "The sweep"): every page of every site, in every state it can be in, looked at at every width and
 * with everything on it pressed. It runs every night (.github/workflows/sweep.yml) and fails on anything it finds; what it
 * covered and what it found are lines of JSON in SWEEP_DIR, which e2e/sweep/run.ts adds up.
 */
test.skip(!process.env.SWEEP_DIR, "only through e2e/sweep/run.ts (SWEEP_DIR)");

const TEMPLATES = new URL("../../../templates/", import.meta.url).pathname;
const SERVICES = loadServices(`${TEMPLATES}catalog.yaml`, `${TEMPLATES}development.yaml`);
/** The pricing page's worked examples name a service and one of its choices together. */
const EXAMPLES = workedExamples(`${TEMPLATES}catalog.yaml`, `${TEMPLATES}development.yaml`);

/** The states a page is pressed in: where its controls differ. In the others it's looked at. */
const PRESSED: SweepState[] = [
  "pseudo",
  "full",
  "empty",
  "error",
  "closed",
  "euro",
  "new",
  "waiting",
  "suspended",
];
const WIDTHS = (info: TestInfo) => (info.project.name.includes("phone") ? [390] : [1440, 1280, 768]);

/** What the UI review's checks must never find; the rest of them are a person's to weigh. */
const GATED = new Set([
  "no-horizontal-scroll",
  "no-text-cut-off",
  "truncation-shows-full-value",
  "never-blank",
  "disabled-says-why",
  "buttons-say-what-they-do",
  "one-time-format",
  "no-internal-codes",
  "one-page-title",
  "tab-title-names-the-page",
  "sentence-case",
  "touch-targets",
  "audit-failed",
]);

/** An address of ours, or someone else's, asked once in the whole worker; ours must answer, and someone else's is listed. */
const answered = new Map<string, Promise<string | null>>();
const ours = Object.values(ORIGIN).map((address) => new URL(address).origin);
function leadsSomewhere(url: string): Promise<string | null> {
  const bare = url.split("#")[0]!;
  // A file the API gives: the contract says whether there's such a thing.
  if (bare.startsWith(API)) {
    return Promise.resolve(
      operationOf("GET", new URL(bare).pathname) ? null : "isn't an address the API has",
    );
  }
  const known = answered.get(bare);
  if (known) {
    return known;
  }
  const asked = ours.includes(new URL(bare).origin)
    ? fetch(bare).then(
        (response) => (response.ok ? null : `answers ${response.status}`),
        (error: unknown) => String(error),
      )
    : Promise.resolve(
        /localhost|127\.0\.0\.1|example\.invalid|undefined|null/.test(bare) ? "isn't a real address" : null,
      );
  answered.set(bare, asked);
  if (!ours.includes(new URL(bare).origin)) {
    write("elsewhere", { url: bare });
  }
  return asked;
}

function write(kind: string, line: object): void {
  mkdirSync(process.env.SWEEP_DIR!, { recursive: true });
  appendFileSync(`${process.env.SWEEP_DIR}/${kind}-${process.pid}.jsonl`, `${JSON.stringify(line)}\n`);
}

/** The person the sweep signs in as has the password it types, kept as the local adapter keeps one (src/auth/oidc.ts). */
async function havePassword(page: Page): Promise<void> {
  const [email, password] = ["asha@example.com", SOMETHING];
  const hash = createHash("sha256").update(`${email}\n${password}`).digest("hex");
  await page.context().addCookies(
    Object.values(ORIGIN).map((url) => ({
      name: "idleo-local-passwords",
      value: encodeURIComponent(JSON.stringify({ [email]: hash })),
      url,
    })),
  );
}

async function open(page: Page, swept: Swept, place: Place, state: SweepState): Promise<() => Promise<void>> {
  page.setDefaultTimeout(15_000);
  page.setDefaultNavigationTimeout(20_000);
  await page.clock.setFixedTime(data.NOW);
  await swept.start();
  await answerStorage(page);
  await answerCheckout(page);
  await havePassword(page);
  const answer = (as: SweepState) =>
    fakeApi(page, pressable(swept, apiIn(place, as)), { delayMs: as === "slow" ? 1500 : 0 });
  const address = `${ORIGIN[place.site]}${place.path}`;
  if (place.signedOut) {
    await answer(state);
  } else {
    // Signed in while everything worked: a sign-in runs out, and a connection drops, on a page someone already has.
    const before = ["expired", "offline", "slow"].includes(state) ? "full" : state;
    await answer(before);
    await signIn(page, "asha", "/", ORIGIN[place.site]);
    if (before !== state) {
      await swept.settle();
      // The newer answers go in over the older, which Playwright asks last: taking the older away first left a moment
      // when a request reached the real port, where nothing listens.
      await answer(state);
    }
  }
  swept.failing = state === "offline";
  swept.refusing = state === "error" || state === "offline";
  if (state === "offline") {
    await page.route(`${API}/**`, (route) => route.abort("internetdisconnected"));
  }
  const wait =
    state in SETTLE ? SETTLE[state as State] : state === "slow" ? 4500 : state === "offline" ? 4500 : 1200;
  const reopen = async () => {
    await page.goto(address);
    await swept.settle(wait + 3000, Math.min(wait, 500));
    if (["error", "offline", "slow"].includes(state)) {
      await page.waitForTimeout(wait);
    }
  };
  await reopen();
  if (state === "expired" && place.site !== "admin") {
    // Asked to sign in again, told why, and brought back here after.
    const at = new URL(page.url());
    const back = at.searchParams.get("next") ?? "/";
    if (!at.pathname.startsWith("/sign-in/") || !at.searchParams.has("expired") || back !== place.path) {
      swept.tell(
        "failed request",
        "a sign-in that ran out doesn't lead to signing in again and back",
        page.url(),
      );
    }
  }
  return reopen;
}

async function look(page: Page, swept: Swept, info: TestInfo, state: SweepState): Promise<void> {
  for (const width of WIDTHS(info)) {
    swept.doing = `looking at it ${width} px wide`;
    if (page.viewportSize()?.width !== width) {
      await page.setViewportSize({ width, height: width < 768 ? 844 : 900 });
      await swept.settle(1500, 150);
    }
    await page.evaluate(() => window.scrollTo(0, 0));
    const found = await audit(page, { phone: width < 768, axe: state !== "loading" });
    for (const problem of found) {
      if (problem.rule.startsWith("axe-")) {
        swept.tell("accessibility", `${problem.rule}: ${problem.detail}`, `${width} px`);
      } else if (GATED.has(problem.rule)) {
        swept.tell("layout", `${problem.rule}: ${problem.detail}`, `${width} px`);
      }
    }
    for (const overlap of await overlaps(page)) {
      swept.tell("layout", `text over text: ${overlap}`, `${width} px`);
    }
  }
}

const only = process.env.SWEEP_STATES?.split(",");
const cases = [
  ...EVERY_PLACE.flatMap((place) => statesOf(place).map((state) => ({ place, state }))),
  ...FIRST_STEPS,
].filter(({ state }) => !only || only.includes(state));

/** The page of each site whose frame (bars, menus, footer) is pressed too. */
const FRAME_AT: Record<string, string> = { app: "/", host: "/", admin: "/admin/", website: "/" };

for (const { place, state } of cases) {
  test(`${place.site} ${place.path} ${state}`, async ({ page }, info) => {
    const swept = new Swept(page);
    const began = Date.now();
    // The device a person adds a passkey on: one that makes them, as their phone or laptop does.
    const device = await page.context().newCDPSession(page);
    await device.send("WebAuthn.enable");
    const { authenticatorId } = await device.send("WebAuthn.addVirtualAuthenticator", {
      options: {
        protocol: "ctap2",
        transport: "internal",
        hasResidentKey: true,
        hasUserVerification: true,
        isUserVerified: true,
      },
    });
    const given = new Given();
    if (state === "pseudo" || state === "rtl") {
      // The website is built with the catalog the API answers with, so its names are given there too.
      given.add(SERVICES);
      given.add(EXAMPLES);
      // Every answer read before the page is, so what the API said is never taken for words of ours.
      const reading = new Set<Promise<void>>();
      page.on("response", (response) => {
        if (
          response.url().startsWith(API) &&
          response.request().method() !== "OPTIONS" &&
          response.status() !== 204
        ) {
          const read: Promise<void> = response.json().then(
            (body: unknown) => given.add(body),
            () => undefined,
          );
          reading.add(read);
          void read.finally(() => reading.delete(read));
        }
      });
      // A body asked for as its page was left never arrives, and what it held was never drawn either.
      const readAnswers = async () => {
        const waiting = [...reading];
        await Promise.race([Promise.allSettled(waiting), page.waitForTimeout(5000)]);
        for (const read of waiting) {
          reading.delete(read);
        }
      };
      swept.onDrawn = async () => {
        await readAnswers();
        let found = await untranslated(page, given, state === "pseudo");
        // An answer that arrived while the page was being read is drawn before it's read here: read it, then look again.
        for (let tries = 0; tries < 3 && found.length > 0; tries++) {
          await page.waitForTimeout(250);
          await readAnswers();
          found = await untranslated(page, given, state === "pseudo");
        }
        for (const { text, where } of found) {
          swept.tell("words", `not translated: "${text.slice(0, 120)}" in ${where}`, swept.doing);
        }
      };
    }
    try {
      const opened = await open(page, swept, place, state);
      // A device holds one passkey an account: the server lists the ones made and the browser refuses another. Each
      // fresh look starts with the device empty, as the next laptop would, so "Add a passkey" can go every time.
      const reopen = async () => {
        await device.send("WebAuthn.clearCredentials", { authenticatorId });
        await opened();
      };
      await swept.onDrawn();
      await look(page, swept, info, state);
      if (PRESSED.includes(state) && !process.env.SWEEP_LOOK_ONLY) {
        await page.setViewportSize(
          info.project.name.includes("phone") ? { width: 390, height: 844 } : { width: 1280, height: 900 },
        );
        await reopen();
        await pressEverything({
          swept,
          reopen,
          withFrame: state === "full" && FRAME_AT[place.site] === place.path,
          leadsSomewhere,
        });
      }
    } catch (error) {
      // A page that couldn't be gone through is a problem, never a page that's left out of the count.
      swept.tell("not finished", swept.doing, String(error).split("\n")[0]!.slice(0, 200));
    }
    write("page", {
      site: place.site,
      path: place.path,
      state,
      project: info.project.name,
      pressed: swept.pressed,
      seconds: Math.round((Date.now() - began) / 1000),
      restless: swept.restless,
      problems: swept.problems,
    });
    expect(
      swept.problems.map(({ kind, what, detail }) => `${kind}: ${what}${detail ? ` (${detail})` : ""}`),
    ).toEqual([]);
  });
}
