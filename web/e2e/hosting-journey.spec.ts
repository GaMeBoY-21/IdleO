import { expect, test, type APIRequestContext } from "@playwright/test";
import { execFile, spawn, type ChildProcess } from "node:child_process";
import { createWriteStream, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { promisify } from "node:util";
import { authorised, getSession, laptop, startAt, user } from "./journey-support";
import { HOST_URL } from "./sites";
import { API, expectAccessible, linkTo, region } from "./support";

/**
 * The owner's journeys against the real local stack (scripts/e2e/agent-online.sh), with a real agent on a fake RTX 4060
 * Laptop that the journey links itself, by approval (ADR 0032, ADR 0023). They run after every other scenario
 * is over, so the machine they add is the only change in the stack, and one after another, on one machine:
 * - link it by approval (`idleo-agent link`, one click on the approval page: no code), see it pending on Hosting, and have
 *   an operator activate it (the one step done by hand; the admin console calls the same service);
 * - pause it and resume it, and see the scheduler follow: one host fewer fits while it's paused;
 * - change its price, and see the quote's range move with it;
 * - earn from a session, and see the Hosting tab, the earnings and the machine's sessions agree with the ledger;
 * - remove it, which signs its agent out and keeps its earnings.
 * The numbers go to E2E_HOSTING_REPORT for the run's summary. Found by test id, region, state and link address, never
 * by the screens' words (web/README.md "Browser tests").
 */
const agentBinary = process.env.E2E_AGENT ?? "";
test.skip(
  !user || !agentBinary,
  "needs the local stack, E2E_WEB_USER and E2E_AGENT (scripts/e2e/agent-online.sh)",
);
test.describe.configure({ mode: "serial" });
// On the host site (ADR 0058).
test.use({ ...laptop, baseURL: HOST_URL });

const run = promisify(execFile);
/** What the journey names its laptop, and the GPU its agent pretends to have: the test's own data. */
const NAME = "Journey laptop";
const GPU = "RTX 4060 Laptop";
const numbers: Record<string, unknown> = {};
const agents: ChildProcess[] = [];
let hostId = "";

function report() {
  const path = process.env.E2E_HOSTING_REPORT;
  if (path) {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, `${JSON.stringify(numbers, null, 2)}\n`);
  }
}

/** The host app's own output, beside the report (private/e2e/hosting-agent.log, kept when the run fails). */
function keepOutput(agent: ChildProcess) {
  const path = process.env.E2E_HOSTING_REPORT;
  const log = createWriteStream(path ? join(dirname(path), "hosting-agent.log") : "/dev/null", {
    flags: "a",
  });
  agent.stdout?.pipe(log, { end: false });
  agent.stderr?.pipe(log, { end: false });
}

test.afterAll(() => agents.forEach((agent) => agent.kill("SIGTERM")));

/** What the host app has written so far (its log is on stderr): to wait on, and to show when it doesn't get there. */
function said(agent: ChildProcess): () => string {
  let text = "";
  const keep = (chunk: Buffer) => (text = (text + chunk.toString()).slice(-20_000));
  agent.stdout?.on("data", keep);
  agent.stderr?.on("data", keep);
  return () => text;
}

/**
 * Waits for the host app to say it connected (connection.rs's "connected host_id=…"). Its first attempts may fail, and it
 * retries with backoff from 1 s doubling to 60 s with jitter, so the wait covers a few retries; if it exits, or never
 * gets there, the test fails at once with the app's own last lines, which say why.
 */
async function connected(agent: ChildProcess, output: () => string, timeoutMs: number): Promise<number> {
  const started = Date.now();
  while (!/\bconnected host_id=/.test(output())) {
    const tail = () => output().split("\n").slice(-25).join("\n");
    if (agent.exitCode !== null) {
      throw new Error(
        `the host app stopped (exit ${agent.exitCode}) before it connected; its last lines:\n${tail()}`,
      );
    }
    if (Date.now() - started > timeoutMs) {
      throw new Error(`the host app didn't connect within ${timeoutMs / 1000} s; its last lines:\n${tail()}`);
    }
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  return Date.now() - started;
}

/** Who rents it: nobody rents their own laptop (ADR 0087), so not the person this journey signs in as. */
const renter = process.env.E2E_RENTER_USER ?? "";

/** How many hosts a quote for a small job says fit now, and the price range among them. */
async function quote(request: APIRequestContext) {
  const response = await request.post(`${API}/v1/session-quotes`, {
    headers: await authorised(request, renter),
    data: { templateId: "cuda-smoke-test", maxSpendPaise: 10_000 },
  });
  expect(response.status()).toBe(200);
  return (await response.json()) as {
    hostsFitNow: number;
    pricePaisePerMin: { min: number; max: number } | null;
  };
}

const earnings = async (request: APIRequestContext) =>
  (await (await request.get(`${API}/v1/earnings`, { headers: await authorised(request) })).json()) as {
    totalPaise: number;
    weekPaise: number;
    history: { entries: { amountPaise: number; minutes: number; machineName: string }[] };
  };

test("offers the released Windows app on Add a laptop, and its link redirects to the setup program", async ({
  page,
  request,
}) => {
  // The script published a small signed release to this stack's storage (ADR 0034), older than the agents, so no agent
  // is offered it as an update.
  const version = process.env.E2E_RELEASE_VERSION ?? "";
  const setupBytes = Number(process.env.E2E_RELEASE_SETUP_BYTES ?? "0");
  expect(version, "E2E_RELEASE_VERSION from scripts/e2e/agent-online.sh").toMatch(/^\d+\.\d+\.\d+$/);
  await startAt(page, "/add/");
  const download = page.locator(`a[href="${API}/v1/agent-releases/latest/setup"]`);
  await expect(download).toBeVisible();
  // Which version, and how big: the release's own figures.
  const line = page.getByTestId("release-line");
  await expect(line).toContainText(version);
  await expect(line).toContainText((setupBytes / 1_000_000).toFixed(1));
  await expectAccessible(page);

  // The link is a redirect to storage, which serves the bare setup program under its own name.
  const redirect = await request.get(`${API}/v1/agent-releases/latest/setup`, { maxRedirects: 0 });
  expect(redirect.status()).toBe(302);
  const location = redirect.headers()["location"] ?? "";
  expect(location).toContain(`/releases/stable/${version}/IdleO-Setup.exe`);
  const setup = await request.get(location);
  expect(setup.status()).toBe(200);
  expect(setup.headers()["content-disposition"]).toBe('attachment; filename="IdleO-Setup.exe"');
  expect((await setup.body()).length).toBe(setupBytes);
  numbers.release = { version, setupBytes };
  report();
});

test("links a laptop by approval: asked for, approved in one click, pending on Hosting, then an operator activates it", async ({
  page,
}) => {
  // The host app, as an owner would run it: `idleo-agent link` asks, prints the approve address (no browser to open on a
  // test machine), and waits. No code is ever shown or typed.
  const dir = mkdtempSync(join(tmpdir(), "idleo-hosting-"));
  const config = join(dir, "agent.toml");
  writeFileSync(
    config,
    `ca_root = "${process.env.E2E_AGENT_CA}"\ndata_dir = "${join(dir, "data")}"\nlog_format = "text"\n\n[control_plane]\nhost = "localhost"\nport = ${process.env.E2E_GRPC_PORT}\n`,
  );
  const asked = Date.now();
  const linking = spawn(
    agentBinary,
    [
      "--config",
      config,
      "link",
      "--api",
      API,
      "--no-browser",
      "--name",
      NAME,
      "--fake-gpu",
      "--fake-gpu-model",
      GPU,
      "--fake-gpu-vram-mb",
      "8188",
    ],
    { stdio: ["ignore", "pipe", "pipe"], env: { ...process.env, IDLEO_LOG: "info" } },
  );
  agents.push(linking);
  keepOutput(linking);
  let output = "";
  linking.stdout.on("data", (chunk: Buffer) => (output += chunk.toString()));
  const finished = new Promise<number | null>((resolve) => linking.on("close", resolve));
  await expect
    .poll(() => /Open this link on any device to approve: (\S+)/.exec(output)?.[1], {
      timeout: 60_000,
    })
    .toBeTruthy();
  const approveUrl = /Open this link on any device to approve: (\S+)/.exec(output)![1]!;
  expect(output).toContain("Waiting for you to approve in the browser");
  // The page the owner would be sent to, on this stack's web app.
  await startAt(page, new URL(approveUrl).pathname);
  // The laptop asking, with its GPU, and beside it the form that approves it.
  await expect(region(page, "asking-title")).toContainText(GPU);
  const asking = region(page, "approve-title");
  await expect(asking.locator('[name="name"]')).toHaveValue(NAME);
  // What they'd earn an hour, and what renters pay.
  await expect(page.getByTestId("earn")).toContainText(/₹\d+\.\d\d.*₹\d+\.\d\d/);
  await expectAccessible(page);
  const approving = Date.now();
  await asking.locator('button[type="submit"]').click();
  const linkedPanel = region(page, "linked-title");
  await expect(linkedPanel).toBeVisible();
  // The agent's poll gets its ticket and finishes linking by itself.
  expect(await finished).toBe(0);
  const linked = Date.now();
  expect(output).toMatch(/Linked to \S… as 'Journey laptop'\. You can close the browser\./);
  numbers.link = {
    askToApproveMs: approving - asked,
    approveToLinkedMs: linked - approving,
    totalMs: linked - asked,
  };
  hostId = new URL(
    (await linkedPanel.locator('a[href^="/laptop/?id="]').getAttribute("href", { timeout: 10_000 })) ?? "",
    "http://x",
  ).searchParams.get("id")!;
  expect(hostId).toMatch(/^[0-9a-f-]{36}$/);

  // Linked, the host app runs and connects. The machine is pending: it is not offered work until it's activated. Hosting
  // may open before the agent's first connection, and reads a pending machine again until it's online.
  const running = spawn(
    agentBinary,
    [
      "--config",
      config,
      "run",
      "--fake-gpu",
      "--fake-gpu-model",
      GPU,
      "--fake-gpu-vram-mb",
      "8188",
      "--fake-free-disk-mb",
      "200000",
      "--dev-runner",
    ],
    { stdio: ["ignore", "pipe", "pipe"], env: { ...process.env, IDLEO_LOG: "info" } },
  );
  agents.push(running);
  keepOutput(running);
  const runningSaid = said(running);
  await page.goto("/");
  // Once the app says it's connected, the page, which reads a pending machine again every 5 s, shows it online.
  numbers.runToConnectedMs = await connected(running, runningSaid, 180_000);
  const tile = page.locator(`a[href="/laptop/?id=${hostId}"][data-state]`).filter({ visible: true }).first();
  await expect(tile).toHaveAttribute("data-state", "pending", { timeout: 20_000 });
  await expectAccessible(page);

  // The check an operator does by hand until onboarding's benchmark exists.
  await run(process.env.E2E_ACTIVATE_HOST!, [hostId], { timeout: 300_000 });
  await page.goto(`/laptop/?id=${hostId}`);
  await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "idle", { timeout: 30_000 });
  await expect(page.getByRole("heading", { level: 1 })).toContainText(NAME);
  await expect(region(page, "right-now")).toHaveAttribute("data-state", "idle");
  await expectAccessible(page);
  await page.getByRole("navigation").locator('a[href="/"]').filter({ visible: true }).first().click();
  // The laptop's row: its state, and its GPU beside it.
  await expect(tile).toHaveAttribute("data-state", "idle");
  await expect(page.getByRole("row").filter({ has: tile })).toContainText(GPU);
  numbers.addedMachine = { hostId, name: NAME };
  report();
});

test("pauses it and resumes it, and one host fewer fits while it's paused", async ({ page, request }) => {
  const before = await quote(request);
  await startAt(page, `/laptop/?id=${hostId}`);
  await page.getByTestId("pause").click();
  await page.locator('[name="pause"][value="hour"]').check();
  await page.getByTestId("pause").click();
  await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "paused");
  await expect(page.getByTestId("resume")).toBeVisible();
  await expectAccessible(page);
  await expect.poll(async () => (await quote(request)).hostsFitNow).toBe(before.hostsFitNow - 1);
  await page.getByTestId("resume").click();
  await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "idle");
  await expect.poll(async () => (await quote(request)).hostsFitNow).toBe(before.hostsFitNow);
  numbers.pause = { hostsFitBefore: before.hostsFitNow, hostsFitWhilePaused: before.hostsFitNow - 1 };
  report();
});

test("changes its price, and the quote's range moves with it", async ({ page, request }) => {
  await startAt(page, `/laptop/price/?id=${hostId}`);
  const shown = region(page, "price-title").locator("output[aria-live]");
  const priceText = (await shown.innerText()).replace(/\s+/g, " ");
  const rupees = /₹(\d+)\.(\d\d)/.exec(priceText)!;
  const hourly = Number(rupees[1]) * 100 + Number(rupees[2]);
  const price = hourly / 60;
  expect(Number.isInteger(price)).toBe(true);
  const before = await quote(request);
  // Its price is the highest on the stack (the others ask 2 paise a minute), so it's the top of the range.
  expect(before.pricePaisePerMin?.max).toBe(price);
  // Each step is ₹0.60 an hour, 1 paisa a minute.
  for (let step = 0; step < 3; step++) {
    await page.getByTestId("raise").click();
  }
  await expect(shown).toContainText(`₹${(((price + 3) * 60) / 100).toFixed(2)}`);
  await page.getByTestId("save").click();
  await expect(page).toHaveURL(/\/laptop\/\?id=/);
  await expect(linkTo(page, `/laptop/price/?id=${hostId}`).filter({ visible: true }).first()).toContainText(
    `₹${((price + 3) * 0.6).toFixed(2)}`,
  );
  await expect.poll(async () => (await quote(request)).pricePaisePerMin?.max).toBe(price + 3);
  numbers.price = {
    before: price,
    after: price + 3,
    quoteMaxBefore: before.pricePaisePerMin?.max,
    quoteMaxAfter: price + 3,
  };
  report();
});

test("earns from a session, and the Hosting tab, earnings and sessions it ran agree with the ledger", async ({
  page,
  request,
}) => {
  // The cheapest host on the stack, so the session comes here: 1 paisa a minute.
  const saved = await request.put(`${API}/v1/hosts/${hostId}/listing`, {
    headers: await authorised(request),
    data: { batchPricePaisePerMin: 1, gpuTempCapC: 85, keepFreeGb: 10 },
  });
  expect(saved.status()).toBe(200);
  // Hosts are ranked as they were up to 3 seconds ago (ADR 0065): once a quote has the new price, so has the next match.
  await expect.poll(async () => (await quote(request)).pricePaisePerMin?.min).toBe(1);
  const booked = await request.post(`${API}/v1/sessions`, {
    headers: { ...(await authorised(request, renter)), "Idempotency-Key": `${user}-hosting-journey` },
    data: { templateId: "charged-run", maxSpendPaise: 10_000 },
  });
  expect(booked.status()).toBe(201);
  const { id } = (await booked.json()) as { id: string };

  await startAt(page, `/laptop/?id=${hostId}`);
  await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "running", {
    timeout: 90_000,
  });
  expect((await getSession(request, id, renter)).hostId).toBe(hostId);
  await expect(region(page, "right-now")).toHaveAttribute("data-state", "running");
  await expectAccessible(page);

  await expect
    .poll(async () => (await getSession(request, id, renter)).settled, { timeout: 300_000 })
    .toBe(true);
  const session = await getSession(request, id, renter);
  // 150 s is 3 started minutes at 1 paisa: charged 3, of which the host keeps 2 (80%, rounded down).
  expect(session.chargedPaise).toBe(3);
  await expect.poll(async () => (await earnings(request)).totalPaise, { timeout: 60_000 }).toBe(2);
  const all = await earnings(request);
  expect(all.weekPaise).toBe(2);
  expect(all.history.entries[0]).toMatchObject({ amountPaise: 2, minutes: 3, machineName: NAME });

  await page.goto("/");
  await expect(region(page, "week-title")).toContainText("₹0.02");
  // The host's home (ADR 0058): the next payout beside the week, and the way to every earning.
  await expect(
    page.getByRole("main").locator('a[href="/payouts/"]').filter({ visible: true }).first(),
  ).toBeVisible();
  await expectAccessible(page);
  await page.getByRole("main").locator('a[href="/earnings/"]').filter({ visible: true }).first().click();
  const history = region(page, "history-title");
  await expect(history).toContainText(NAME);
  await expect(history).toContainText("+₹0.02");
  await expectAccessible(page);
  await page.goto(`/sessions/?id=${hostId}`);
  const row = page.getByRole("main").locator("tr[data-state]").first();
  await expect(row).toHaveAttribute("data-state", /^completed$/i);
  await expect(row).toContainText("+₹0.02");
  await expect(page.getByRole("main")).not.toContainText(renter);
  await expectAccessible(page);
  numbers.earnings = {
    sessionId: id,
    chargedPaise: session.chargedPaise,
    totalPaise: all.totalPaise,
    weekPaise: all.weekPaise,
  };
  report();
});

test("removes it, which signs its agent out and keeps what it earned", async ({ page, request }) => {
  await startAt(page, `/laptop/?id=${hostId}`);
  await page.getByTestId("manage").click();
  await page.getByTestId("remove").click();
  const sheet = page.getByRole("dialog");
  await expect(sheet).toContainText(NAME);
  await expectAccessible(page);
  await sheet.getByTestId("confirm").click();
  await expect(page).toHaveURL(`${HOST_URL}/`);
  // No laptops left: the home is the pitch again.
  await expect(region(page, "pitch-title")).toBeVisible();
  const gone = await request.get(`${API}/v1/hosts/${hostId}`, { headers: await authorised(request) });
  expect(gone.status()).toBe(410);
  expect(((await gone.json()) as { type: string }).type).toBe("/problems/host-removed");
  expect((await earnings(request)).totalPaise).toBe(2);
  await page.goto("/earnings/");
  await expect(page.getByRole("main")).toContainText("₹0.02");
  numbers.removed = { hostId, earningsKept: 2 };
  report();
});
