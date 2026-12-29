import { expect, test, type Locator, type Page } from "@playwright/test";
import { formatMoney } from "../src/lib/money";
import { mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import {
  authorised,
  book,
  EXAMPLES_FILE,
  examples,
  fileOf,
  freeGpu,
  getSession,
  laptop,
  MODEL_FOLDER,
  modelFolder,
  secondsTo,
  startAt,
  user,
  trackApiRate,
} from "./journey-support";
import { streamDropJourney } from "./journey-stream";
import { API, expectAccessible, linkTo, region, signIn, words } from "./support";

/**
 * The renter's journeys against the real local stack (scripts/e2e/agent-online.sh), with real agents running the
 * sessions on their development runner. The script creates E2E_WEB_USER and grants it ₹500 before this runs; the
 * journeys share their hosts, so they run one after another.
 * - a booked session followed on Home to its charge (booked through the API), its end then told in the bell and
 *   the list of notifications, read with "Mark all read";
 * - on a laptop, from Home through "Fine-tune a model": a GPU picked from the list, a generated model folder and examples uploaded, Quick, a
 *   budget, "Rent this GPU", the session live to settled, and its adapter downloaded and read; then Run again,
 *   filled from it with the same files from My files;
 * - an upload interrupted by a reload, carrying on from its last part when the same file is chosen again;
 * - a host with too little disk (the only 24 GB GPU) never offered the session, though it's online and idle;
 * - not enough credit; cancelling an upload; the event stream dropping and coming back;
 * - on a phone, stopping a running session.
 * The fine-tune's and the resumed upload's numbers go to E2E_JOURNEY_REPORT for the run's summary. Found by test id,
 * region, state and link address, never by the screens' words (web/README.md "Browser tests").
 */
test.skip(!user, "needs the local stack and E2E_WEB_USER (scripts/e2e/agent-online.sh)");
test.describe.configure({ mode: "serial" });

const numbers: Record<string, unknown> = {};

/** The session screen says which state it's in. */
const inState = (page: Page, state: string | RegExp, timeout = 5_000) =>
  expect(page.getByTestId("session")).toHaveAttribute("data-state", state, { timeout });
/** The booking's questions, by the id of the heading that names each. */
const yourModel = (page: Page) => region(page, "input-model");
const yourData = (page: Page) => region(page, "input-data");
/** An input's upload: `data-phase` is where it stands ("ready" once it's in My files), `data-percent` how far. */
const upload = (input: Locator) => input.getByTestId("upload-line");
const yourRequest = (page: Page) => page.getByTestId("your-request");
function report() {
  const path = process.env.E2E_JOURNEY_REPORT;
  if (path) {
    mkdirSync(path.slice(0, path.lastIndexOf("/")), { recursive: true });
    writeFileSync(path, `${JSON.stringify(numbers, null, 2)}\n`);
  }
}

test("a booked session shows live on the home screen, through to its charge", async ({ page, request }) => {
  await signIn(page, user);
  if (new URL(page.url()).pathname === "/welcome/") {
    await expect(page.getByRole("main")).toContainText("₹500.00");
    await page.getByTestId("go-home").click();
  }
  const credit = linkTo(page.getByRole("main"), "/credit/").first();
  await expect(credit).toContainText("₹500.00");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  // "Run again" is the last setup of a service Home offers: none yet.
  const bookAgain = page.getByRole("main").locator('a[href*="from="]');
  await expect(bookAgain).toHaveCount(0);
  await expectAccessible(page);

  const session = await book(request, "cuda-smoke-test", "web-journey");
  await page.reload();
  // The live tile: the time it has run and what it has cost so far.
  const bar = linkTo(page, `/session/?id=${session.id}`);
  await expect(bar).toContainText(/\d+:\d\d/, { timeout: 90_000 });
  await expect(bar).toContainText(/₹\d+\.\d\d/);
  await expectAccessible(page);

  // The smoke test runs 20 s: one started minute at its host's price, charged once metering closes the session.
  await expect(bar).toHaveCount(0, { timeout: 120_000 });
  await expect
    .poll(async () => (await getSession(request, session.id)).settled, { timeout: 120_000 })
    .toBe(true);
  const charged = (await getSession(request, session.id)).chargedPaise;
  expect(charged).toBeGreaterThan(0);
  // A test job isn't a service Home offers, so it never has "Run again" (its charge is on the session).
  await expect(bookAgain).toHaveCount(0);
  await page.reload();
  await expect(credit).toContainText(formatMoney(50_000 - charged), { timeout: 30_000 });
  await linkTo(page, "/sessions/").filter({ visible: true }).first().click();
  await linkTo(page, "/sessions/?show=ended").filter({ visible: true }).first().click();
  await linkTo(page.getByRole("main"), `/session/?id=${session.id}`).first().click();
  await expect(page).toHaveURL(new RegExp(`/session/\\?id=${session.id}`));
  await inState(page, "COMPLETED");
  await expect(page.getByTestId("charged")).toHaveAttribute("data-paise", String(charged));
  await expect(page.getByTestId("charged")).toContainText(formatMoney(charged));
  await expectAccessible(page);

  // Its end reached the bell and the list, with what it cost (ADR 0026), beside the sign-in on this phone: the script
  // signed the same person in first, from another device.
  await page.goto("/");
  const bell = page.locator('a[href="/notifications/"][aria-label]').filter({ visible: true });
  await expect(bell).toContainText("2", { timeout: 30_000 });
  await bell.click();
  const list = region(page, "notifications-title");
  const told = list.locator('li[data-kind="session-completed"]');
  await expect(told).toHaveCount(1);
  await expect(told).toContainText(formatMoney(charged));
  // Straight to what it made.
  await expect(linkTo(told, `/session/?id=${session.id}#outputs`)).toBeVisible();
  const signedIn = list.locator('li[data-kind="new-device-sign-in"]');
  await expect(signedIn).toHaveCount(1);
  await expect(list.locator('li[data-read="false"]')).toHaveCount(2);
  await expectAccessible(page);
  await page.getByTestId("mark-read").click();
  await expect(list.locator('li[data-read="false"]')).toHaveCount(0);
  await expect(page.getByTestId("mark-read")).toBeDisabled();
  await page.reload();
  await expect(list.locator('li[data-read="true"]')).toHaveCount(2);
  await expect(bell).not.toContainText(/\d/);
  await told.getByRole("link").click();
  await expect(page).toHaveURL(new RegExp(`/session/\\?id=${session.id}`));
});

test.describe("on a laptop", () => {
  test.use(laptop);
  let fineTuned: string | null = null;

  test("from Home, Fine-tune a model: a GPU, a model folder, examples, Quick, Rent, live to the adapter", async ({
    page,
    request,
  }) => {
    test.setTimeout(420_000);
    const model = modelFolder();
    await startAt(page, "/");
    const requestsInBusiestMinute = trackApiRate(page);
    await linkTo(page.getByRole("main"), "/browse/?service=fine-tune").first().click();
    await expect(page).toHaveURL(/\/browse\/\?service=fine-tune$/);
    // Every GPU listed can run it: the first free one is picked.
    const listed = page.getByTestId("gpus").locator('[data-gpu][data-state="free"]').first();
    await expect(listed).toBeVisible({ timeout: 60_000 });
    const gpuId = (await listed.getAttribute("data-gpu"))!;
    await listed.getByTestId("rent").click();
    await expect(page).toHaveURL(new RegExp(`/start/\\?gpu=${gpuId}`));
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();

    // The last quote the screen showed before "Rent this GPU": the picked GPU's own price.
    let quote: {
      pricePerHour: { min: number; max: number };
      holdPaise: number;
      vramNeededMb: number;
    } | null = null;
    page.on("response", async (r) => {
      if (r.url().endsWith("/v1/session-quotes") && r.ok()) {
        quote = (await r.json()) as typeof quote;
      }
    });
    const chosenAt = Date.now();
    await page.getByTestId("model-folder").setInputFiles(model.path);
    await page.getByTestId("data-file").setInputFiles(examples());
    await expect(upload(yourModel(page))).toHaveAttribute("data-phase", "ready", { timeout: 60_000 });
    await expect(upload(yourData(page))).toHaveAttribute("data-phase", "ready", { timeout: 60_000 });
    const uploadSeconds = (Date.now() - chosenAt) / 1000;
    // 12 MiB of weights: 2,048 + 700 x 0.012 GiB, under the template's 6,144 MB, so its class: 8 GB (the quote's, below).
    await expect(page.getByTestId("model-line")).toBeVisible();
    await region(page, "preset-thoroughness").locator('button[value="quick"]').click();
    await region(page, "budget").locator('button[value="5000"]').click();
    await expect(yourRequest(page)).toContainText(`${MODEL_FOLDER}/`);
    await expect(yourRequest(page).getByTestId("picked-gpu")).toHaveAttribute("data-state", "free");
    await expect(page.getByTestId("request")).toBeEnabled({ timeout: 30_000 });
    await expectAccessible(page);

    const created = page.waitForResponse(
      (r) => r.url().endsWith("/v1/sessions") && r.request().method() === "POST",
    );
    // What was asked for is read on its way out: the app sends a Request made from another, whose body the browser
    // only shows for a routed request.
    let sent: unknown = null;
    await page.route("**/v1/sessions", (route) => {
      if (route.request().method() === "POST") sent = route.request().postDataJSON();
      return route.continue();
    });
    const pressedAt = Date.now();
    await page.getByTestId("request").click();
    const response = await created;
    const asked = sent as { gpu: string; gpuPricePerHour: number };
    const session = (await response.json()) as { id: string };
    await expect(page).toHaveURL(new RegExp(`/session/\\?id=${session.id}`));
    await inState(page, "RUNNING", 120_000);
    const runningSeconds = (Date.now() - pressedAt) / 1000;
    const live = await getSession(request, session.id);
    const hostId = live.hostId;
    // ADR 0087: the GPU that was picked, at the price that was shown, and never more: what was asked for, what was quoted
    // and what the session runs at are one price, with 30 minutes of it held, within the budget.
    const quoted = quote!;
    expect(asked.gpu).toBe(gpuId);
    expect(quoted.vramNeededMb).toBe(8_000);
    expect(quoted.pricePerHour).toEqual({ min: asked.gpuPricePerHour, max: asked.gpuPricePerHour });
    expect(live.pricePerHour).toBe(asked.gpuPricePerHour);
    expect(quoted.holdPaise).toBe(Math.min(Math.ceil(asked.gpuPricePerHour / 2), 5_000));
    expect(live.reservedPaise).toBeLessThanOrEqual(quoted.holdPaise);
    // The job's own log line, what it read from the model's folder: its words are the job's, not the screen's.
    await expect(page.getByTestId("log-panel")).toContainText(words("your model: 3 files"), {
      timeout: 60_000,
    });
    await expectAccessible(page);

    await inState(page, "COMPLETED", 240_000);
    const outputs = region(page, "outputs-title");
    const adapter = outputs.locator('a[href*="adapter_model.safetensors"]');
    await expect(adapter).toBeVisible({ timeout: 60_000 });
    const bytes = await (await request.get((await adapter.getAttribute("href"))!)).body();
    const length = Number(bytes.readBigUInt64LE(0));
    const header = JSON.parse(bytes.subarray(8, 8 + length).toString()) as Record<string, { dtype?: string }>;
    expect(Object.keys(header).filter((name) => name !== "__metadata__")).toHaveLength(8);
    const log = outputs.locator('a[href*="training_log.json"]');
    const training = (await (await request.get((await log.getAttribute("href"))!)).json()) as {
      epochs: number;
      training_examples: number;
    };
    // Quick sets one epoch over the 40 examples.
    expect([training.epochs, training.training_examples]).toEqual([1, 40]);
    await expect
      .poll(async () => (await getSession(request, session.id)).settled, { timeout: 120_000 })
      .toBe(true);
    const done = await getSession(request, session.id);
    expect(done.chargedPaise).toBeGreaterThan(0);
    expect(done.presets).toEqual({ thoroughness: "quick" });
    expect(done.maxSpendPaise).toBe(5_000);
    await expectAccessible(page);
    fineTuned = session.id;

    numbers.fineTune = {
      modelFiles: model.files,
      modelBytes: Object.values(model.files).reduce((sum, size) => sum + size, 0),
      uploadSeconds: Number(uploadSeconds.toFixed(1)),
      vramNeededMb: done.vramNeededMb,
      hostId,
      pricePerHour: live.pricePerHour,
      quotedHoldPaise: quoted.holdPaise,
      heldPaise: live.reservedPaise,
      requestToRunningSeconds: Number(runningSeconds.toFixed(1)),
      serverRunningAfterSeconds: secondsTo(done, "RUNNING"),
      adapterBytes: bytes.length,
      chargedPaise: done.chargedPaise,
      // The renter limit is 60 a minute (ADR 0025); the booking, its uploads and following it live stay well under.
      requestsInBusiestMinute: requestsInBusiestMinute(),
    };
    expect(requestsInBusiestMinute(), "API requests in the busiest minute").toBeLessThanOrEqual(45);
    report();
  });

  test("Run again: the same model and data from My files, and Quick", async ({ page }) => {
    test.skip(fineTuned === null, "needs the fine-tune above");
    await startAt(page, `/session/?id=${fineTuned!}`);
    await page.getByTestId("again").click();
    await expect(page).toHaveURL(/template=fine-tune-simulated&from=/);
    // Running it again starts by picking the GPU (ADR 0087): the list keeps what to run and the session to start from.
    await page.locator('a[href^="/start/?gpu="]').first().click();
    await expect(page).toHaveURL(/\/start\/\?gpu=.*template=fine-tune-simulated&from=/);
    await expect(region(page, "preset-thoroughness").locator('button[value="quick"]')).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    await expect(region(page, "budget").locator('button[value="5000"]')).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    await expect(yourModel(page).locator('input[value="files"]')).toBeChecked();
    // The one picked is the model the session used.
    await expect(yourModel(page).locator('button[aria-pressed="true"]')).toContainText(`${MODEL_FOLDER}/`);
    await expect(yourRequest(page)).toContainText(EXAMPLES_FILE);
    await expectAccessible(page);
  });

  test("an upload interrupted by a reload carries on from its last part", async ({ page, request }) => {
    const path = fileOf("big-examples.jsonl", 24);
    await startAt(page, (await freeGpu(request, "fine-tune-simulated")).start);
    page.on("dialog", (dialog) => void dialog.accept());
    // Storage takes the first two parts; the rest wait, as if the connection had dropped.
    let taken = 0;
    const takenParts: number[] = [];
    await page.route(/\/idleo-local\/uploads\//, async (route) => {
      if (route.request().method() !== "PUT") {
        await route.continue();
      } else if (taken < 2) {
        taken++;
        // Parts go up several at a time, so which two storage takes first isn't always parts 1 and 2.
        takenParts.push(Number(new URL(route.request().url()).searchParams.get("partNumber")));
        await route.continue();
      }
    });
    // The progress shows a part's bytes as storage takes them; its ETag, which resuming needs, arrives with storage's
    // answer a moment later. So the reload waits for both answers.
    const answered = new Promise<void>((resolve) => {
      let count = 0;
      page.on("response", (r) => {
        if (r.request().method() === "PUT" && r.url().includes("/idleo-local/uploads/") && r.ok()) {
          count++;
          if (count === 2) {
            resolve();
          }
        }
      });
    });
    const opened = page.waitForResponse(
      (r) => r.url().endsWith("/v1/uploads") && r.request().method() === "POST",
    );
    const startedAt = Date.now();
    await yourData(page).getByTestId("data-file").setInputFiles(path);
    const first = ((await (await opened).json()) as { upload: { id: string } }).upload.id;
    // Two 5 MiB parts of 24 MiB.
    await expect(upload(yourData(page))).toHaveAttribute("data-percent", "41", { timeout: 30_000 });
    await answered;
    await page.waitForTimeout(500);

    await page.unrouteAll({ behavior: "ignoreErrors" });
    await page.reload();
    const parts: number[] = [];
    page.on("request", (r) => {
      if (r.method() === "PUT" && r.url().includes("/idleo-local/uploads/")) {
        parts.push(Number(new URL(r.url()).searchParams.get("partNumber")));
      }
    });
    const again = page.waitForResponse(
      (r) => r.url().endsWith("/v1/uploads") && r.request().method() === "POST",
    );
    await yourData(page).getByTestId("data-file").setInputFiles(path);
    const resumed = (await (await again).json()) as { upload: { id: string } };
    await expect(upload(yourData(page))).toHaveAttribute("data-phase", "ready", { timeout: 60_000 });
    const totalSeconds = (Date.now() - startedAt) / 1000;
    expect(resumed.upload.id).toBe(first);
    // Only what storage didn't take is sent again.
    expect(takenParts).toHaveLength(2);
    expect(parts.sort((a, b) => a - b)).toEqual([1, 2, 3, 4, 5].filter((part) => !takenParts.includes(part)));
    const ready = await request.get(`${API}/v1/uploads/${first}`, { headers: await authorised(request) });
    expect(((await ready.json()) as { upload: { status: string; sizeBytes: number } }).upload).toMatchObject({
      status: "ready",
      sizeBytes: statSync(path).size,
    });
    numbers.resumedUpload = {
      sizeBytes: readFileSync(path).length,
      parts: 5,
      takenBeforeTheReload: 2,
      resumedFromPart: parts[0],
      sentAfterTheReload: parts.length,
      totalSeconds: Number(totalSeconds.toFixed(1)),
    };
    report();
  });

  test("a host with too little disk is never offered the session, though it's online and idle", async ({
    page,
    request,
  }) => {
    const host = process.env.E2E_SMALL_DISK_HOST;
    test.skip(!host, "needs the small-disk host (scripts/e2e/agent-online.sh)");
    // The only 24 GB GPU is online and idle, as availability counts it...
    const availability = (await (
      await request.get(`${API}/v1/availability`, { headers: await authorised(request) })
    ).json()) as { gpus: { vramMb: number; hostsIdle: number }[] };
    expect(availability.gpus.filter((gpu) => gpu.vramMb >= 24_000)).toEqual([
      expect.objectContaining({ hostsIdle: 1 }),
    ]);
    // ...but its disk can't hold a session's scratch space, so for a 24 GB session nothing is free.
    await startAt(page, "/browse/?template=needs-big-gpu");
    await expect(page.getByTestId("tell-me")).toBeVisible({ timeout: 30_000 });
    await expect(page.locator("[data-gpu]")).toHaveCount(0);
    await expectAccessible(page);
    const headers = await authorised(request);
    const refused = await request.post(`${API}/v1/sessions`, {
      headers: { ...headers, "Idempotency-Key": `${user}-web-no-gpu` },
      data: { templateId: "needs-big-gpu", maxSpendPaise: 10_000 },
    });
    expect(refused.status()).toBe(409);
    expect(((await refused.json()) as { type: string }).type).toBe("/problems/no-gpu-free");
    // With a ceiling it's booked, and ends without a host: no offer was ever made.
    const booked = await request.post(`${API}/v1/sessions`, {
      headers: { ...headers, "Idempotency-Key": `${user}-web-small-disk` },
      data: { templateId: "needs-big-gpu", maxSpendPaise: 10_000, maxPricePaisePerMin: 100 },
    });
    const { id } = (await booked.json()) as { id: string };
    await expect
      .poll(async () => (await getSession(request, id)).state, { timeout: 30_000 })
      .toBe("NO_HOST_FREE");
    const ended = await getSession(request, id);
    expect(ended.events.map((event) => event.state)).toEqual(["REQUESTED", "NO_HOST_FREE"]);
    expect(ended.events.at(-1)?.reason).toBe("no_candidate");
  });

  test("not enough credit: both numbers, and the fix in place of the button", async ({ page, request }) => {
    await startAt(page, (await freeGpu(request, "cuda-smoke-test")).start, `${user}-broke`);
    // What's held and the ₹0.00 they have, both said; not a dead end: the button is the fix, Credit, which comes back.
    const fix = yourRequest(page).locator('a[href^="/credit/?next="]');
    await expect(fix).toBeVisible({ timeout: 30_000 });
    await expect(yourRequest(page)).toContainText("₹0.00");
    await expect(fix).toContainText(/₹\d+\.\d\d/);
    await expect(page.getByTestId("request")).toHaveCount(0);
    await expectAccessible(page);
  });

  test("cancelling an upload deletes it", async ({ page, request }) => {
    await startAt(page, (await freeGpu(request, "echo-input")).start);
    // Slow storage down, so the upload is still going when it's cancelled.
    await page.route(/\/idleo-local\/uploads\//, async (route) => {
      await new Promise((resolve) => setTimeout(resolve, 3_000));
      await route.continue().catch(() => undefined);
    });
    const opened = page.waitForResponse(
      (r) => r.url().endsWith("/v1/uploads") && r.request().method() === "POST",
    );
    await page.getByTestId("file-file").setInputFiles(fileOf("big.bin", 24));
    const upload = ((await (await opened).json()) as { upload: { id: string } }).upload;
    await page.getByTestId("cancel-upload").click();
    await expect(page.getByTestId("upload-line")).toHaveAttribute("data-phase", "none");
    await expect
      .poll(
        async () => {
          const response = await request.get(`${API}/v1/uploads/${upload.id}`, {
            headers: await authorised(request),
          });
          return ((await response.json()) as { upload: { status: string } }).upload.status;
        },
        { timeout: 30_000 },
      )
      .toBe("deleted");
  });

  test("a PDF as the model is refused with the reason, before anything is sent and before Rent", async ({
    page,
    request,
  }) => {
    await startAt(page, (await freeGpu(request, "fine-tune-simulated")).start);
    let uploadOpened = false;
    page.on("request", (r) => {
      uploadOpened ||= r.url().endsWith("/v1/uploads") && r.method() === "POST";
    });
    await page.getByTestId("model-file").setInputFiles(fileOf("paper.pdf", 1));
    // Each refused with its reason, said where it was chosen, and never uploaded.
    await expect(yourModel(page).getByRole("alert")).not.toBeEmpty();
    await expect(upload(yourModel(page))).toHaveAttribute("data-phase", "none");
    await page.getByTestId("data-file").setInputFiles(fileOf("notes.pdf", 1));
    await expect(yourData(page).getByRole("alert")).not.toBeEmpty();
    await expect(upload(yourData(page))).toHaveAttribute("data-phase", "none");
    expect(uploadOpened).toBe(false);
    await expectAccessible(page);
  });

  test("the stream drops: the screen says so, keeps polling, and the stream comes back", streamDropJourney);
});

test("on a phone: a running session stopped, with its charge, and no Run again for a test job", async ({
  page,
  request,
}) => {
  const session = await book(request, "long-run", "web-stop");
  await startAt(page, `/session/?id=${session.id}`);
  await inState(page, "RUNNING", 90_000);
  await page.getByTestId("stop").click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toBeVisible();
  await expectAccessible(page);
  await dialog.getByTestId("confirm").click();
  await expect(dialog).toBeHidden();
  // Saving a last checkpoint, then done, with what it was charged once metering has settled it.
  await inState(page, /^(FINISHING|COMPLETED)$/);
  await inState(page, "COMPLETED", 90_000);
  await expect
    .poll(async () => (await getSession(request, session.id)).settled, { timeout: 90_000 })
    .toBe(true);
  const settled = await getSession(request, session.id);
  await expect(page.getByTestId("charged")).toHaveAttribute("data-paise", String(settled.chargedPaise), {
    timeout: 90_000,
  });
  await expectAccessible(page);
  // long-run is a test job, which isn't offered, so there is no "Run again" (Run again for an offered service is
  // the fine-tune journey above).
  await expect(page.getByTestId("again")).toHaveCount(0);
});
