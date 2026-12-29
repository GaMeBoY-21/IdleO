import { expect, test, type Page } from "@playwright/test";
import { availability } from "../fixtures-public";
import { ORIGIN } from "../places";
import { fakeApi, linkTo, recordLayoutShifts, watchConsole } from "../support";

/**
 * The marketing pages beyond what the sweep presses (web/DESIGN.md "The website"): in Safari's and Firefox's engines as
 * well as Chrome's, with a phone's address bar coming and going, a tab left and come back to, a window resized halfway down,
 * reduced motion, a weak device, the visitor's currency, and the planet: smooth, and still once it's out of sight. The live
 * one needs a real GPU (SWEEP_GPU=1, a Mac); without one, the still frame and everything else are checked.
 */
test.skip(!process.env.SWEEP_DIR, "only through e2e/sweep/run.ts (SWEEP_DIR)");
test.use({ baseURL: ORIGIN.website });

const MARKETING = ["/", "/rent/", "/earn/"];
const gpu = process.env.SWEEP_GPU === "1";

const api = () => ({
  "/v1/public/availability": { json: { ...availability(10_000), currency: "INR" } },
  "/v1/public/markets": {
    json: { countries: [{ country: "IN", currency: "INR", language: "en", renting: true, hosting: true }] },
  },
});

/** Scrolls from where the page is to its end, as a hand would, and back to what `each` saw on the way. */
async function scrollThrough(page: Page, steps: number, each?: () => Promise<void>): Promise<void> {
  const height = await page.evaluate(() => document.documentElement.scrollHeight - innerHeight);
  for (let step = 1; step <= steps; step++) {
    await page.evaluate((y) => window.scrollTo({ top: y, behavior: "instant" }), (height * step) / steps);
    await page.waitForTimeout(40);
    await each?.();
  }
}

for (const path of MARKETING) {
  test(`${path} reads, scrolls and opens its questions, with nothing moving or failing`, async ({
    page,
  }, info) => {
    const finish = watchConsole(page);
    await fakeApi(page, api());
    const shifts = info.project.name.includes("chrome") ? await recordLayoutShifts(page) : null;
    await page.goto(path);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await page.waitForTimeout(1500);
    expect((await shifts?.())?.total ?? 0, "nothing moves as it loads").toBe(0);
    await scrollThrough(page, 40);
    for (const question of await page.locator("details").all()) {
      await question.locator("summary").click();
      await expect(question).toHaveAttribute("open", "");
      await expect(question.locator("p")).toBeVisible();
      const answer = await question.locator("p").boundingBox();
      expect(answer!.height, "the answer is drawn whole").toBeGreaterThan(15);
      await question.locator("summary").click();
      await expect(question).not.toHaveAttribute("open", "");
    }
    const wide = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
    expect(wide, "nothing reaches past the side").toBeLessThanOrEqual(0);
    finish();
  });
}

test("going between the pages and back keeps each whole", async ({ page }) => {
  // This one leaves the home page while the planet's worker may still be loading, and Safari's engine on Linux calls a load
  // cut off that way a failed access check. The tests that stay on the page would still fail on a real one.
  const finish = watchConsole(page, /planet-worker-[\w-]+\.js due to access control checks/);
  await fakeApi(page, api());
  await page.goto("/");
  const title = page.getByRole("heading", { level: 1 });
  const home = (await title.textContent()) ?? "";
  await linkTo(page, "/rent/").first().click();
  await expect(page).toHaveURL(/\/rent\/$/);
  await expect(title).not.toHaveText(home);
  const rent = (await title.textContent()) ?? "";
  await page.goBack();
  await expect(title).toHaveText(home);
  await page.goForward();
  await expect(title).toHaveText(rent);
  finish();
});

test("the currency: every figure changes together, stays chosen, and says the old one if it can't", async ({
  page,
}) => {
  let refuse = false;
  const euros = availability(10_000);
  await fakeApi(page, {
    ...api(),
    "/v1/public/availability": (_call, request) => {
      const asked = new URL(request.url()).searchParams.get("currency");
      return refuse ? { status: 503 } : { json: { ...euros, currency: asked === "EUR" ? "EUR" : "INR" } };
    },
  });
  await page.goto("/rent/");
  const choice = page.locator("[data-currency] select");
  await expect(choice).toBeVisible();
  await choice.selectOption("EUR");
  await expect(page.locator('[data-class-row="12"] [data-role="price"]')).toContainText("€");
  await expect(page.locator("main [data-money]").first()).toContainText("€");
  expect(await page.locator("main").innerText(), "no figure is left in rupees").not.toContain("₹");
  await page.reload();
  await expect(choice).toHaveValue("EUR");
  refuse = true;
  await choice.selectOption("INR");
  await page.waitForTimeout(500);
  await expect(choice, "the menu says what the figures are in").toHaveValue("EUR");
});

test("with storage off, the currency still changes", async ({ page }) => {
  const finish = watchConsole(page);
  await page.addInitScript(() => {
    Object.defineProperty(window, "localStorage", {
      get: () => {
        throw new DOMException("The operation is insecure.", "SecurityError");
      },
    });
  });
  await fakeApi(page, {
    ...api(),
    "/v1/public/availability": (_call, request) => ({
      json: {
        ...availability(),
        currency: new URL(request.url()).searchParams.get("currency") === "USD" ? "USD" : "INR",
      },
    }),
  });
  await page.goto("/rent/");
  await page.locator("[data-currency] select").selectOption("USD");
  await expect(page.locator('[data-class-row="12"] [data-role="price"]')).toContainText("$");
  finish();
});

test.describe("reduced motion", () => {
  test.use({ contextOptions: { reducedMotion: "reduce" } });
  test("draws the still planet, moves nothing, and every word is there", async ({ page }) => {
    const finish = watchConsole(page);
    await fakeApi(page, api());
    await page.goto("/");
    await expect(page.locator('[data-planet][data-ready="still"]')).toBeAttached({ timeout: 15_000 });
    await scrollThrough(page, 20);
    const hidden = await page.evaluate(
      () =>
        [...document.querySelectorAll("main h2, main p")].filter((element) => {
          const style = getComputedStyle(element);
          return Number(style.opacity) < 0.9 || style.visibility === "hidden";
        }).length,
    );
    expect(hidden, "headings and lines still waiting to appear").toBe(0);
    finish();
  });
});

test("a weak device gets the still planet, over the one the page painted", async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(navigator, "hardwareConcurrency", { get: () => 2 }));
  await fakeApi(page, api());
  await page.goto("/");
  await expect(page.locator('[data-planet][data-ready="still"] canvas')).toBeAttached({ timeout: 15_000 });
  const lit = await page.evaluate(() => {
    const canvas = document.querySelector<HTMLCanvasElement>("[data-planet] canvas")!;
    const disc = document.querySelector<HTMLElement>("[data-planet]")!.getBoundingClientRect();
    const box = canvas.getBoundingClientRect();
    const { data } = canvas.getContext("2d")!.getImageData(0, 0, canvas.width, canvas.height);
    const scale = canvas.width / box.width;
    let inside = 0;
    let outside = 0;
    for (let index = 3; index < data.length; index += 4) {
      if (data[index]! > 40) {
        const pixel = (index - 3) / 4;
        const x = (pixel % canvas.width) / scale + box.left - (disc.left + disc.width / 2);
        const y = Math.floor(pixel / canvas.width) / scale + box.top - (disc.top + disc.height / 2);
        if (Math.hypot(x, y) <= disc.width / 2 + 4) {
          inside += 1;
        } else {
          outside += 1;
        }
      }
    }
    return { inside, outside };
  });
  expect(lit.inside, "lights on the planet").toBeGreaterThan(500);
  // An arc from one city to another may rise a little past the edge.
  expect(lit.outside / lit.inside, "and not beside it").toBeLessThan(0.05);
});

test.describe("the live planet", () => {
  test.skip(!gpu, "needs a real GPU: SWEEP_GPU=1");

  /** The planet's own frame, small: which of its pixels are lit, and whether it's stretched. */
  const seen = (page: Page) =>
    page.evaluate(
      () =>
        new Promise<{ lit: number; square: boolean; picture: string }>((done) =>
          requestAnimationFrame(() => {
            const canvas = document.querySelector<HTMLCanvasElement>("[data-planet] canvas")!;
            const small = document.createElement("canvas");
            small.width = small.height = 96;
            const context = small.getContext("2d")!;
            context.drawImage(canvas, 0, 0, 96, 96);
            const { data } = context.getImageData(0, 0, 96, 96);
            let lit = 0;
            for (let index = 3; index < data.length; index += 4) {
              lit += data[index]! > 20 ? 1 : 0;
            }
            done({ lit, square: canvas.width === canvas.height, picture: small.toDataURL() });
          }),
        ),
    );
  const live = (page: Page) =>
    expect(page.locator('[data-planet][data-ready="live"]')).toBeAttached({ timeout: 15_000 });

  test("scrolls smoothly at a quarter of the speed, and draws nothing once it's off the screen", async ({
    page,
  }, info) => {
    test.skip(!info.project.name.includes("chrome"), "only Chrome can be slowed down");
    const finish = watchConsole(page);
    await fakeApi(page, api());
    // The planet is drawn in a worker: its draws are counted there.
    const coming = page.waitForEvent("worker");
    await page.goto("/");
    const planet = await coming;
    await live(page);
    await planet.evaluate(() => {
      const counted = self as unknown as { draws: number };
      counted.draws = 0;
      const gl = WebGLRenderingContext.prototype as unknown as Record<
        "drawArrays",
        (...args: number[]) => void
      >;
      gl.drawArrays = new Proxy(gl.drawArrays, {
        apply: (draw, context, args) => {
          counted.draws++;
          Reflect.apply(draw, context, args);
        },
      });
    });
    const session = await page.context().newCDPSession(page);
    await session.send("Emulation.setCPUThrottlingRate", { rate: 4 });
    await page.evaluate(() => {
      const frames: number[] = [];
      let last = performance.now();
      const tick = (now: number) => {
        frames.push(now - last);
        last = now;
        requestAnimationFrame(tick);
      };
      requestAnimationFrame(tick);
      (window as unknown as { frames: number[] }).frames = frames;
    });
    const height = await page.evaluate(() => document.documentElement.scrollHeight - innerHeight);
    await page.mouse.move(400, 400);
    for (let y = 0; y < height; y += 120) {
      await page.mouse.wheel(0, 120);
      await page.waitForTimeout(16);
    }
    const frames = await page.evaluate(() => (window as unknown as { frames: number[] }).frames.slice(5));
    const sorted = [...frames].sort((a, b) => a - b);
    const at = (share: number) => Math.round(sorted[Math.floor(sorted.length * share)]!);
    const said = `${frames.length} frames at 4x slower: median ${at(0.5)} ms, 95% under ${at(0.95)} ms, longest ${at(0.9999)} ms`;
    info.annotations.push({ type: "frames", description: said });
    console.log(said);
    expect(at(0.95), said).toBeLessThanOrEqual(34);
    const draws = () => planet.evaluate(() => (self as unknown as { draws: number }).draws);
    const before = await draws();
    expect(before, "drawn while it was on the screen").toBeGreaterThan(0);
    await page.waitForTimeout(1000);
    expect((await draws()) - before, "drawn off the screen").toBe(0);
    finish();
  });

  test("survives a window resized, a tab left for a while, and the GPU taken away", async ({ page }) => {
    const finish = watchConsole(page);
    await fakeApi(page, api());
    const coming = page.waitForEvent("worker");
    await page.goto("/");
    const planet = await coming;
    await live(page);
    for (const [width, height] of [
      [900, 700],
      [390, 844],
      // A phone's address bar going away, and coming back.
      [390, 760],
      [390, 844],
      [1440, 900],
    ] as const) {
      await page.setViewportSize({ width, height });
      await page.waitForTimeout(700);
      const drawn = await seen(page);
      expect(drawn.lit, `drawn at ${width} x ${height}`).toBeGreaterThan(200);
      expect(drawn.square, `not stretched at ${width} x ${height}`).toBe(true);
    }
    const hide = (hidden: boolean) =>
      page.evaluate((value) => {
        Object.defineProperty(document, "hidden", { value, configurable: true });
        document.dispatchEvent(new Event("visibilitychange"));
      }, hidden);
    await hide(true);
    await page.waitForTimeout(600);
    await hide(false);
    await page.waitForTimeout(600);
    expect((await seen(page)).lit, "drawn after coming back").toBeGreaterThan(200);
    // The next frame loses the GPU, and a resize draws one.
    await planet.evaluate(() => {
      const gl = WebGLRenderingContext.prototype as unknown as Record<
        "drawArrays",
        (...args: number[]) => void
      >;
      gl.drawArrays = new Proxy(gl.drawArrays, {
        apply: (draw, context: WebGLRenderingContext, args) => {
          Reflect.apply(draw, context, args);
          context.getExtension("WEBGL_lose_context")?.loseContext();
        },
      });
    });
    await page.setViewportSize({ width: 1280, height: 800 });
    await expect(page.locator('[data-planet][data-ready="still"] canvas')).toHaveCount(1);
    expect((await seen(page)).lit, "the still frame in its place").toBeGreaterThan(200);
    finish();
  });
});
