import { expect, type APIRequestContext, type Page } from "@playwright/test";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { busiestMinute } from "./api-rate";
import { API, signIn } from "./support";

/**
 * What the journeys share (web/e2e/journey.spec.ts): the renter scripts/e2e/agent-online.sh creates and funds,
 * tokens as its operator tooling gets them, and the API calls a journey makes around what it does in the browser.
 */
export const user = process.env.E2E_WEB_USER ?? "";
const signInServer = process.env.SIGN_IN_URL ?? "http://localhost:8099/idleo-local";
export const MIB = 1024 * 1024;

export const laptop = {
  viewport: { width: 1280, height: 800 },
  isMobile: false,
  hasTouch: false,
  deviceScaleFactor: 1,
};

/** The same invented user, as the script's operator tooling signs in. */
export async function token(request: APIRequestContext, who = user): Promise<string> {
  const response = await request.post(`${signInServer}/token`, {
    form: {
      grant_type: "client_credentials",
      client_id: who,
      client_secret: "unused",
      scope: "openid",
      auth_time: String(Math.floor(Date.now() / 1000)),
    },
  });
  return ((await response.json()) as { access_token: string }).access_token;
}

export const authorised = async (request: APIRequestContext, who = user) => ({
  Authorization: `Bearer ${await token(request, who)}`,
});

export interface Session {
  id: string;
  state: string;
  settled: boolean;
  hostId: string | null;
  chargedPaise: number;
  reservedPaise: number;
  maxSpendPaise: number;
  maxPricePaisePerMin: number;
  pricePaisePerMin: number | null;
  pricePerHour: number | null;
  vramNeededMb: number;
  presets: Record<string, string>;
  inputs: Record<string, { uploadId: string | null; url: string | null }>;
  createdAt: string;
  events: { state: string; reason: string; at: string }[];
}

export async function getSession(request: APIRequestContext, id: string, who = user): Promise<Session> {
  const response = await request.get(`${API}/v1/sessions/${id}`, {
    headers: await authorised(request, who),
  });
  return (await response.json()) as Session;
}

/** Books through the API, as the CLI would, for journeys about what comes after booking; the server sets the ceiling. */
export async function book(request: APIRequestContext, templateId: string, key: string): Promise<Session> {
  const response = await request.post(`${API}/v1/sessions`, {
    headers: { ...(await authorised(request)), "Idempotency-Key": `${user}-${key}` },
    data: { templateId, maxSpendPaise: 10_000 },
  });
  expect(response.status()).toBe(201);
  return (await response.json()) as Session;
}

/** The first GPU a renter is offered for a template now, as `GET /v1/gpus` lists it, and its address in the app; the journeys
 * share their hosts, so one that's busy is waited for. */
export async function freeGpu(
  request: APIRequestContext,
  templateId: string,
  who = user,
): Promise<{ id: string; pricePerHour: number; start: string }> {
  let found: { id: string; pricePerHour: number } | undefined;
  await expect
    .poll(
      async () => {
        const response = await request.get(`${API}/v1/gpus?free=true&templateId=${templateId}`, {
          headers: await authorised(request, who),
        });
        found = ((await response.json()) as { gpus: { id: string; pricePerHour: number }[] }).gpus[0];
        return found !== undefined;
      },
      { timeout: 60_000 },
    )
    .toBe(true);
  return { ...found!, start: `/start/?gpu=${found!.id}&template=${templateId}` };
}

/** Seconds from a session's request to the first time it reached `state`, as the control plane recorded it. */
export function secondsTo(session: Session, state: string): number | null {
  const at = session.events.find((event) => event.state === state)?.at;
  return at ? Number(((Date.parse(at) - Date.parse(session.createdAt)) / 1000).toFixed(1)) : null;
}

/** Stops a session through the API, so the next journey finds the host free; then waits until it's settled. */
export async function stopAndSettle(request: APIRequestContext, id: string): Promise<void> {
  await request.post(`${API}/v1/sessions/${id}/stop`, {
    headers: await authorised(request),
    data: { checkpointFirst: false },
  });
  await expect.poll(async () => (await getSession(request, id)).settled, { timeout: 120_000 }).toBe(true);
}

/**
 * How many requests the page makes to the API in its busiest minute, counted as the control plane's request limit
 * counts them (ADR 0025): every call to /v1 but a CORS preflight and a log read with a cursor, and an event stream
 * once. The end-to-end run lifts the limit, so this is how we know the web app stays well under 60 a minute.
 */
export function trackApiRate(page: Page): () => number {
  const times: number[] = [];
  const api = new URL(API);
  page.on("request", (request) => {
    const url = new URL(request.url());
    const free = /^\/v1\/sessions\/[^/]+\/logs$/.test(url.pathname) && url.searchParams.has("cursor");
    if (
      url.origin === api.origin &&
      url.pathname.startsWith("/v1/") &&
      request.method() !== "OPTIONS" &&
      !free
    ) {
      times.push(Date.now());
    }
  });
  return () => busiestMinute(times);
}

export async function startAt(page: Page, path: string, who = user) {
  await signIn(page, who);
  if (new URL(page.url()).pathname === "/welcome/") {
    await page.getByTestId("go-home").click();
    await page.waitForURL((url) => url.pathname === "/");
  }
  await page.goto(path);
}

/**
 * A generated model folder on disk, as "Choose folder" reads it: config.json, tokenizer.json and 12 MiB of weights,
 * the shape of a real model's folder; never a real model (CLAUDE.md, real data).
 */
export const MODEL_FOLDER = "finetune-model";

export function modelFolder(): { path: string; files: Record<string, number> } {
  const path = join(mkdtempSync(join(tmpdir(), "idleo-journey-")), MODEL_FOLDER);
  mkdirSync(path);
  const files: Record<string, Buffer> = {
    "config.json": Buffer.from('{"model_type": "llama", "hidden_size": 64, "num_hidden_layers": 2}\n'),
    "tokenizer.json": Buffer.from('{"version": "1.0", "model": {"type": "BPE", "vocab": {}}}\n'),
    "model-00001-of-00001.safetensors": randomBytes(12 * MIB),
  };
  Object.entries(files).forEach(([name, bytes]) => writeFileSync(join(path, name), bytes));
  return {
    path,
    files: Object.fromEntries(Object.entries(files).map(([name, bytes]) => [name, bytes.length])),
  };
}

/** Forty generated training examples, one JSON object a line, in a file of their own. */
export const EXAMPLES_FILE = "examples.jsonl";

export function examples(): string {
  const path = join(mkdtempSync(join(tmpdir(), "idleo-journey-")), EXAMPLES_FILE);
  const lines = Array.from(
    { length: 40 },
    (_, i) =>
      `{"prompt": "Question ${i + 1}: what is ${i + 1} plus ${i + 1}?", "completion": "${2 * (i + 1)}"}`,
  );
  writeFileSync(path, `${lines.join("\n")}\n`);
  return path;
}

/** A generated file of `mib` MiB on disk, so choosing it again gives the browser the same file. */
export function fileOf(name: string, mib: number): string {
  const path = join(mkdtempSync(join(tmpdir(), "idleo-journey-")), name);
  writeFileSync(path, randomBytes(mib * MIB));
  return path;
}
