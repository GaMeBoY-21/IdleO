import { expect, test, type Page } from "@playwright/test";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import * as data from "./fixtures";
import {
  capture,
  expectAccessible,
  fakeApi,
  fakeStorage,
  linkTo,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * Book a GPU in every state (web/DESIGN.md "Workspace", docs/design/redesign/book-finetune-laptop.html), light and dark,
 * phone and laptop: the services; a service's screen built from its template (inputs, plain questions, budget,
 * Advanced, and "Your request" with the best free GPU and its price); a model folder uploading; My files; a model too
 * big for any GPU here; and the ways a request can't go ahead. The API and storage answer from fixtures; the quote
 * follows the server-set ceiling (ADR 0021) and the memory the form asks for.
 */
const MIB = 1024 * 1024;
const fineTune = data.templateList.find((t) => t.id === "qlora-finetune")!;

type QuoteBody = { maxPricePerHour?: number | null; maxSpendPaise: number; vramNeededMb?: number };
type UploadBody = { name: string; files: { path: string; sizeBytes: number }[] };

function api(overrides: Record<string, Answer> = {}): Record<string, Answer> {
  return {
    "/v1/me": { json: data.me() },
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
    "/v1/availability": { json: data.availability },
    "/v1/uploads": (_call, request) =>
      request.method() === "POST"
        ? { json: data.uploadOf(request.postDataJSON() as UploadBody), status: 201 }
        : { json: data.uploadsPage() },
    "/v1/uploads/[^/]+/part-urls": (_call, request) => ({
      json: data.partLinks((request.postDataJSON() as { partNumbers: number[] }).partNumbers),
    }),
    "/v1/uploads/[^/]+/complete": { json: data.newUpload("my-llm", 24 * MIB, "ready") },
    "/v1/uploads/[^/]+": { json: data.sessionUpload },
    "/v1/session-quotes": (_call, request) => data.quoteAnswer(request.postDataJSON() as QuoteBody),
    ...overrides,
  };
}

let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

const FINE_TUNE = "/book/?service=fine-tune";
const request = (page: Page) => page.getByTestId("request");
const yourRequest = (page: Page) => page.getByTestId("your-request");
const services = (page: Page) => page.getByRole("main").locator('a[href^="/book/?service="]');

/** A generated model folder on disk, as "Choose folder" reads one: a config, a tokenizer and the weights. */
function modelFolder(weightsMib = 24): string {
  const folder = join(mkdtempSync(join(tmpdir(), "idleo-model-")), "my-llm");
  mkdirSync(folder);
  writeFileSync(join(folder, "config.json"), '{"model_type": "llama"}');
  writeFileSync(join(folder, "tokenizer.json"), '{"version": "1.0"}');
  writeFileSync(join(folder, "model.safetensors"), Buffer.alloc(weightsMib * MIB, 7));
  return folder;
}

test("what to run", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", "/book/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  // The services as two large cards, each the way into its form.
  await expect(services(page)).toHaveCount(2);
  await expect(linkTo(page, FINE_TUNE)).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "book-pick");
});

test("what to run, while the catalog loads", async ({ page }, info) => {
  await fakeApi(page, api({ "/v1/templates": "hold" }));
  await signIn(page, "asha", "/book/");
  await expect(page.getByTestId("loading")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "book-pick-loading");
});

test("Fine-tune a model: three plain questions, the best free GPU and its price", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", FINE_TUNE);
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  await expect(linkTo(page, "/book/").filter({ visible: true }).first()).toBeVisible();
  // Three steps (what to run, your files, budget and confirm), each with its questions under it.
  for (const step of ["step-what", "step-files", "step-budget"]) {
    await expect(region(page, step)).toBeVisible();
  }
  for (const question of ["preset-thoroughness", "input-model", "input-data", "budget"]) {
    await expect(region(page, question).getByRole("heading", { level: 3 })).toBeVisible();
  }
  // Without a model yet, the template's least memory: the 6 GB RTX 3060 and the 12 GB RTX 4080s fit, 6 to 18 paise a
  // minute; the server's ceiling is 18, held 30 minutes within the ₹100 budget.
  const quote = data.quote(undefined, 10_000, data.asha.wallet, data.availability, 6_144)!;
  expect([quote.hostsFitNow, quote.holdPaise]).toEqual([3, 540]);
  const standard = region(page, "preset-thoroughness").locator('button[value="standard"]');
  await expect(standard).toHaveAttribute("aria-pressed", "true");
  // 45 minutes at 6 to 18 paise: ₹2.70 to ₹8.10.
  await expect(standard).toContainText("≈ ₹3–8");
  await expect(region(page, "budget").locator('button[value="10000"]')).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await expect(yourRequest(page).getByTestId("gpu-card")).toHaveAttribute("data-state", "quoted");
  await expect(yourRequest(page).getByTestId("gpu-card")).toContainText(words("Best free 6 GB GPU"));
  await expect(yourRequest(page).getByTestId("card-names")).toContainText(
    words("RTX 3060 Laptop, RTX 4080 Laptop"),
  );
  await expect(yourRequest(page)).toContainText(words("₹3.60–10.80/h"));
  await expect(yourRequest(page)).toContainText(words("₹5.40 is held while it runs. You have ₹462.12."));
  await expectAccessible(page);
  await capture(page, info, "book-fine-tune");
  // The model and the data are still to give: pressing points at them.
  await request(page).click();
  await expect(region(page, "input-model").getByRole("alert")).not.toBeEmpty();
  await expect(region(page, "input-data").getByRole("alert")).not.toBeEmpty();
});

test("a model folder uploading, sized for its GPU while it goes", async ({ page }, info) => {
  await fakeApi(page, api());
  await fakeStorage(page, { hold: true });
  await signIn(page, "asha", FINE_TUNE);
  const opened = page.waitForRequest((r) => r.url().endsWith("/v1/uploads") && r.method() === "POST");
  await page.getByTestId("model-folder").setInputFiles(modelFolder());
  const body = (await opened).postDataJSON() as UploadBody;
  expect(body.name).toBe("my-llm");
  expect(body.files.map((file) => file.path).sort()).toEqual([
    "config.json",
    "model.safetensors",
    "tokenizer.json",
  ]);
  const model = region(page, "input-model");
  await expect(model.getByRole("progressbar")).toBeVisible();
  await expect(model.getByTestId("cancel-upload")).toBeVisible();
  await expect(request(page)).toBeDisabled();
  await expect(request(page)).toContainText(/\d+%/);
  // The quote goes on while it uploads, with the memory its size needs: 2,048 + 700 x 0.02 GiB, the 8 GB class.
  await expect(yourRequest(page).getByTestId("gpu-card")).toContainText(words("Best free 8 GB GPU"));
  await expect(page.getByTestId("model-line")).toContainText(words("Your 24 MB model needs an 8 GB GPU."));
  if (info.project.name.includes("laptop")) {
    // The laptop's request card names it; a phone's sheet keeps to the GPU and the button.
    await expect(yourRequest(page)).toContainText(words("my-llm/"));
  }
  await expectAccessible(page);
  await capture(page, info, "book-uploading");
});

test("from My files, and a model too big for any GPU here", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", FINE_TUNE);
  const model = region(page, "input-model");
  await model.locator('input[value="files"]').check();
  const choices = model.getByTestId("my-files");
  await expect(choices.getByRole("button")).toHaveCount(4);
  const sevenB = choices.getByRole("button").filter({ hasText: words("my-llm-7b/") });
  await expect(sevenB).toContainText(words("4.6 GB · 4 files · last used 22 min ago"));
  await choices
    .getByRole("button")
    .filter({ hasText: words("llama-3-70b") })
    .click();
  // 2,048 + 700 x 38 = 28,648 MB: more than the biggest GPU here, so the card says so and the request can't be made.
  const card = page.getByTestId("gpu-card");
  await expect(card).toHaveAttribute("data-state", "too-big");
  await expect(card).toContainText(
    words("Your model needs about 29 GB of GPU memory.The biggest GPUs on IdleO have 24 GB."),
  );
  await expect(request(page)).toBeDisabled();
  await expect(linkTo(model, "/files/")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "book-too-big");
  await sevenB.click();
  await expect(page.getByTestId("model-line")).toContainText(words("Your 4.6 GB model needs an 8 GB GPU."));
});

test("a model as a link, and Advanced opened", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", FINE_TUNE);
  const model = region(page, "input-model");
  await model.locator('input[value="link"]').check();
  await model.locator('[name="inputs.model.url"]').fill("https://huggingface.co/asha/my-llm-7b");
  await expect(page.getByTestId("model-line")).toContainText(
    words("We can't see a link's size; set GPU memory in Advanced if it's large."),
  );
  await page.locator('[aria-controls="advanced"]').click();
  await expect(page.locator('[name="params.epochs"]')).toHaveValue("3");
  await expect(page.locator('[name="params.lora_rank"][value="16"]')).toBeChecked();
  await expect(page.locator('[name="vramMb"]')).toHaveValue("");
  await expect(page.locator('[name="maxPerHour"]')).toHaveValue("");
  await page.locator('[name="vramMb"]').selectOption("16000");
  // Only the 24 GB RTX 4090 has 16 GB, and none of those is free.
  await expect(page.getByTestId("gpu-card")).toHaveAttribute("data-state", "none-free");
  await expectAccessible(page);
  await capture(page, info, "book-advanced");
});

test("Run your code: a folder, a command and the GPU memory it needs", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", "/book/?service=run-code");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  for (const step of ["step-what", "step-files", "step-budget"]) {
    await expect(region(page, step)).toBeVisible();
  }
  for (const question of ["param-command", "gpu-memory", "input-code", "input-data"]) {
    await expect(region(page, question).getByRole("heading", { level: 3 })).toBeVisible();
  }
  await expect(page.locator('[name="params.command"]')).toHaveValue("python main.py");
  const memory = region(page, "gpu-memory");
  await expect(memory.locator('input[value="8"]')).toBeChecked();
  await expect(yourRequest(page).getByTestId("gpu-card")).toContainText(words("Best free 8 GB GPU"));
  await memory.locator('input[value="12"]').check();
  await expect(yourRequest(page).getByTestId("gpu-card")).toContainText(words("Best free 12 GB GPU"));
  await expectAccessible(page);
  await capture(page, info, "book-run-code");
});

test("a file too large is refused before anything is sent", async ({ page }, info) => {
  const small = {
    ...fineTune,
    inputs: fineTune.inputs.map((input) => (input.name === "data" ? { ...input, maxSizeBytes: MIB } : input)),
  };
  await fakeApi(page, api({ "/v1/templates": { json: { ...data.templates, templates: [small] } } }));
  await signIn(page, "asha", FINE_TUNE);
  const created = page.waitForRequest("**/v1/uploads", { timeout: 1_000 }).catch(() => null);
  await page.getByTestId("data-file").setInputFiles({
    name: "chats.jsonl",
    mimeType: "application/jsonl",
    buffer: Buffer.alloc(2 * MIB, 7),
  });
  await expect(region(page, "input-data").getByRole("alert")).toContainText(
    words("chats.jsonl is 2.0 MB. Your training data takes up to 1.0 MB."),
  );
  expect(await created).toBeNull();
  await expectAccessible(page);
  await capture(page, info, "book-too-large");
});

test("not enough credit, with both numbers", async ({ page }, info) => {
  await fakeApi(
    page,
    api({
      "/v1/wallet": { json: data.low.wallet },
      "/v1/session-quotes": (_call, request) =>
        data.quoteAnswer(request.postDataJSON() as QuoteBody, data.low.wallet),
    }),
  );
  await signIn(page, "asha", FINE_TUNE);
  await expect(yourRequest(page)).toContainText(
    words("₹5.40 is held while it runs, and you have ₹4.60. You need ₹0.80 more, or a lower budget."),
  );
  // Not a dead end: the button is the fix, Credit, which comes back to this booking.
  await expect(request(page)).toHaveCount(0);
  await expect(linkTo(yourRequest(page), `/credit/?next=${encodeURIComponent(FINE_TUNE)}`)).toContainText(
    "₹0.80",
  );
  await expectAccessible(page);
  await capture(page, info, "book-short");
});

test("no GPU is free right now: the request waits", async ({ page }, info) => {
  await fakeApi(
    page,
    api({
      "/v1/availability": { json: data.noAvailability },
      "/v1/session-quotes": (_call, request) =>
        data.quoteAnswer(request.postDataJSON() as QuoteBody, data.asha.wallet, data.noAvailability),
    }),
  );
  await signIn(page, "asha", FINE_TUNE);
  await expect(page.getByTestId("gpu-card")).toHaveAttribute("data-state", "none-free");
  await expect(yourRequest(page)).toContainText(
    words("No GPU is free right now. We look again every 15 seconds."),
  );
  await expect(request(page)).toBeDisabled();
  await expectAccessible(page);
  await capture(page, info, "book-none-free");
});

test("an answer the server refuses comes back on its field, in Advanced", async ({ page }, info) => {
  await fakeApi(
    page,
    api({
      "/v1/session-quotes": {
        status: 400,
        problem: "validation-failed",
        errors: [{ field: "params.learning_rate", detail: "must be at most 0.01" }],
      },
    }),
  );
  await signIn(page, "asha", FINE_TUNE);
  await expect(page.locator('[aria-controls="advanced"]')).toHaveAttribute("aria-expanded", "true");
  await expect(page.locator('[name="params.learning_rate"]')).toHaveAttribute("aria-invalid", "true");
  await expectAccessible(page);
  await capture(page, info, "book-refused-field");
});
