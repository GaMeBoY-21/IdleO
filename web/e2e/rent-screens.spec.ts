import { expect, test, type Page } from "@playwright/test";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import * as data from "./fixtures";
import { gpuApi, gpus, RTX_3050, RTX_4060, RTX_4080 } from "./fixtures-gpus";
import {
  capture,
  expectAccessible,
  fakeApi,
  fakeStorage,
  linkTo,
  onPhone,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * Picking a GPU and renting it (web/DESIGN.md "Workspace", ADR 0087), light and dark, phone and laptop: the GPUs online, two
 * side by side, one GPU, nothing online; then renting one: what to run on it, a template's questions (inputs, plain questions,
 * budget, Advanced) with the GPU and its price in view, a model folder uploading, My files, a model too big for it, a GPU that
 * goes or gets dearer while the renter is there, and the ways it can't go ahead. The API and storage answer from fixtures.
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
    ...gpuApi(),
    ...overrides,
  };
}

let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

const FINE_TUNE = `/start/?gpu=${RTX_4060.id}&service=fine-tune&template=qlora-finetune`;
const request = (page: Page) => page.getByTestId("request");
const yourRequest = (page: Page) => page.getByTestId("your-request");
const picked = (page: Page) => yourRequest(page).getByTestId("picked-gpu");
const card = (page: Page, id: string) => page.getByTestId("gpus").locator(`[data-gpu="${id}"]`);

/** A generated model folder on disk, as "Choose folder" reads one: a config, a tokenizer and the weights. */
function modelFolder(weightsMib = 24): string {
  const folder = join(mkdtempSync(join(tmpdir(), "idleo-model-")), "my-llm");
  mkdirSync(folder);
  writeFileSync(join(folder, "config.json"), '{"model_type": "llama"}');
  writeFileSync(join(folder, "tokenizer.json"), '{"version": "1.0"}');
  writeFileSync(join(folder, "model.safetensors"), Buffer.alloc(weightsMib * MIB, 7));
  return folder;
}

test("the GPUs online, and two of them side by side", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", "/browse/");
  await expect(page.getByTestId("gpus").locator("[data-gpu]")).toHaveCount(gpus.length);
  // What a card says is what the API said; one that isn't free has no Rent, and a figure nobody measured says so.
  await expect(card(page, RTX_4080.id)).toContainText(words("12 GB GPU memory"));
  await expect(card(page, RTX_4080.id)).toContainText("₹10.80");
  await expect(card(page, RTX_4080.id).getByTestId("rent")).toBeVisible();
  await expect(card(page, RTX_3050.id)).toContainText(words("Speed not measured"));
  await expect(
    page.getByTestId("gpus").locator('[data-gpu][data-state="in-use"]').getByTestId("rent"),
  ).toHaveCount(0);
  await expectAccessible(page);
  await capture(page, info, "gpus");
  await card(page, RTX_4080.id).locator('input[name="compare"]').check();
  await card(page, RTX_3050.id).locator('input[name="compare"]').check();
  await page.getByTestId("open-compare").click();
  await expect(page.getByRole("table")).toContainText(words("Not measured"));
  await expectAccessible(page);
  await capture(page, info, "gpus-compared");
});

test("the GPUs, while they load", async ({ page }, info) => {
  await fakeApi(page, api({ "/v1/gpus": "hold" }));
  await signIn(page, "asha", "/browse/");
  await expect(page.getByTestId("loading")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "gpus-loading");
});

test("one GPU, and what to run on it", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", `/browse/?id=${RTX_4060.id}`);
  await expect(page.getByRole("heading", { level: 1 })).toContainText(words("RTX 4060 Laptop"));
  await expectAccessible(page);
  await capture(page, info, "one-gpu");
  await page.getByTestId("rent").click();
  await expect(page).toHaveURL(new RegExp(`/start/\\?gpu=${RTX_4060.id}`));
  await expect(region(page, "what").locator('button[value="qlora-finetune"]')).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "rent-what");
});

test("Fine-tune a model: three plain questions, with the GPU and its price", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", FINE_TUNE);
  await expect(page.getByRole("heading", { level: 1 })).toContainText(words("Rent RTX 4060 Laptop"));
  // Three steps (what to run, your files, budget and confirm), each with its questions under it.
  for (const step of ["step-what", "step-files", "step-budget"]) {
    await expect(region(page, step)).toBeVisible();
  }
  for (const question of ["preset-thoroughness", "input-model", "input-data", "budget"]) {
    await expect(region(page, question).getByRole("heading", { level: 3 })).toBeVisible();
  }
  const standard = region(page, "preset-thoroughness").locator('button[value="standard"]');
  await expect(standard).toHaveAttribute("aria-pressed", "true");
  // 45 minutes at ₹7.20 an hour: ₹5.40.
  await expect(standard).toContainText("≈ ₹5");
  await expect(region(page, "budget").locator('button[value="10000"]')).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await expect(picked(page)).toHaveAttribute("data-state", "free");
  await expect(picked(page)).toContainText(words("RTX 4060 Laptop"));
  await expect(picked(page)).toContainText("₹7.20");
  // Held: 30 minutes of it, within the ₹100 budget.
  await expect(yourRequest(page)).toContainText(words("₹3.60 is held while it runs. You have ₹462.12."));
  await expectAccessible(page);
  await capture(page, info, "rent-fine-tune");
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
  await expect(page.getByTestId("model-line")).toContainText(words("Your 24 MB model needs an 8 GB GPU."));
  if (!onPhone(info)) {
    // The laptop's card names it; a phone's sheet keeps to the GPU and the button.
    await expect(yourRequest(page)).toContainText(words("my-llm/"));
  }
  await expectAccessible(page);
  await capture(page, info, "rent-uploading");
});

test("from My files, and a model too big for this GPU", async ({ page }, info) => {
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
  // 2,048 + 700 x 38 = 28,648 MB: more than this GPU has, so it says so, and that no other one online has it.
  await expect(yourRequest(page).getByTestId("too-big")).toContainText(
    words("Your model needs about 29 GB of GPU memory. This one has 8 GB."),
  );
  await expect(yourRequest(page).getByTestId("other-gpus")).toHaveAttribute("data-state", "none");
  await expect(request(page)).toBeDisabled();
  await expect(linkTo(model, "/files/")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "rent-too-big");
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
    words("We can't see a link's size. Check that your model fits this GPU's memory."),
  );
  await page.locator('[aria-controls="advanced"]').click();
  await expect(page.locator('[name="params.epochs"]')).toHaveValue("3");
  await expect(page.locator('[name="params.lora_rank"][value="16"]')).toBeChecked();
  // A secret is off until it's chosen, and choosing one says who could read it (ADR 0088).
  const secrets = page.getByTestId("secrets");
  await expect(secrets.getByTestId("secret-warning")).toHaveCount(0);
  await secrets.locator('[name="secret-HF_TOKEN"]').check();
  await secrets.locator('[name="variable-HF_TOKEN"]').check();
  await expect(secrets.getByTestId("secret-warning")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "rent-advanced");
});

test("Run your code: a folder and a command", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", `/start/?gpu=${RTX_4060.id}&service=run-code&template=run-python`);
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
  for (const step of ["step-what", "step-files", "step-budget"]) {
    await expect(region(page, step)).toBeVisible();
  }
  for (const question of ["param-command", "input-code", "input-data"]) {
    await expect(region(page, question).getByRole("heading", { level: 3 })).toBeVisible();
  }
  await expect(page.locator('[name="params.command"]')).toHaveValue("python main.py");
  await expectAccessible(page);
  await capture(page, info, "rent-run-code");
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
  await capture(page, info, "rent-too-large");
});

test("the GPU gets dearer, then goes, while the renter is there: a yes first, then others to choose", async ({
  page,
}, info) => {
  let now = RTX_4060;
  await fakeApi(page, api({ "/v1/gpus/[^/]+": () => ({ json: now }) }));
  await signIn(page, "asha", FINE_TUNE);
  await expect(picked(page)).toHaveAttribute("data-state", "free");
  now = { ...RTX_4060, pricePerHour: 840 };
  const dearer = yourRequest(page).getByTestId("price-changed");
  await expect(dearer).toContainText(words("It's ₹8.40 an hour now, not ₹7.20."), { timeout: 20_000 });
  await expect(request(page)).toBeDisabled();
  await expectAccessible(page);
  await capture(page, info, "rent-price-changed");
  await dearer.getByRole("button").click();
  await expect(picked(page)).toContainText("₹8.40");
  now = { ...now, state: "in-use" };
  await expect(yourRequest(page).getByTestId("gpu-gone")).toBeVisible({ timeout: 20_000 });
  await expect(request(page)).toBeDisabled();
  // Others it could run on, each theirs to choose: nothing is put in its place.
  await expect(yourRequest(page).getByTestId("other-gpus")).toContainText(words("RTX 4080 Laptop"));
  await expect(page).toHaveURL(new RegExp(RTX_4060.id));
  await expectAccessible(page);
  await capture(page, info, "rent-gone");
});

test("not enough credit, with both numbers", async ({ page }, info) => {
  const short = { ...data.low.wallet, availablePaise: 210 };
  await fakeApi(
    page,
    api({
      "/v1/wallet": { json: short },
      "/v1/session-quotes": (_call, request) => data.quoteAnswer(request.postDataJSON() as QuoteBody, short),
    }),
  );
  await signIn(page, "asha", FINE_TUNE);
  await expect(yourRequest(page)).toContainText(
    words("₹3.60 is held while it runs, and you have ₹2.10. You need ₹1.50 more, or a lower budget."),
  );
  // Not a dead end: the button is the fix, Credit, which comes back here.
  await expect(request(page)).toHaveCount(0);
  await expect(linkTo(yourRequest(page), `/credit/?next=${encodeURIComponent(FINE_TUNE)}`)).toContainText(
    "₹1.50",
  );
  await expectAccessible(page);
  await capture(page, info, "rent-short");
});

test("no GPU is online: the kinds we take, and being told when one is free", async ({ page }, info) => {
  await fakeApi(page, api(gpuApi([])));
  await signIn(page, "asha", "/browse/");
  await expect(region(page, "tell-me").getByRole("button")).toBeVisible();
  await expect(region(page, "kinds-title")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "gpus-none");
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
  await capture(page, info, "rent-refused-field");
});
