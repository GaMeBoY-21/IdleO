import type { components } from "../src/api/schema.gen";
import { NOW } from "./fixtures";
import { REFUND_SPLIT } from "./fixtures-trust";

type Schemas = components["schemas"];
export type Host = Schemas["HostResponse"];
export type HostSession = Schemas["HostSession"];
export type EarningsEntry = Schemas["EarningsEntry"];
export type OwnerEarnings = Schemas["OwnerEarnings"];
export type Telemetry = Schemas["Telemetry"];
export type HostLink = Schemas["LinkResponse"];

/**
 * The invented data for the hosting screens (ADR 0023), built the way e2e/fixtures.ts builds a renter's: nothing here is
 * typed as a figure of its own. A session's earnings come from its minutes and its machine's price, the way a settlement
 * works them (a host keeps 80% of each 15-minute window, rounded down); every earnings entry is one such window or a
 * giveback; the machines' totals, the week and the days are sums of those entries. src/test/hosting-fixtures.test.ts
 * checks the sums. NOW is Wednesday 7 October 2026, 12:04 in India.
 */
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const WINDOW = 15;
const COMMISSION = 20;

const id = (n: number) => `01a11300-0000-7000-8000-${n.toString(16).padStart(12, "0")}`;
const iso = (ms: number) => new Date(ms).toISOString();
const ago = (ms: number) => iso(NOW.getTime() - ms);

/** What a host keeps of an amount: the share a settlement gives it, rounded down. */
export const hostShare = (paise: number) => Math.floor((paise * (100 - COMMISSION)) / 100);

/** What a host earns for `minutes` at `price` a minute, settled in windows of 15 minutes, as metering does. */
export function earnedFor(minutes: number, price: number): number {
  return windows(minutes).reduce((sum, window) => sum + hostShare(window * price), 0);
}

/** 41 minutes settle as 15, 15 and 11. */
export const windows = (minutes: number): number[] => {
  const out: number[] = [];
  for (let left = minutes; left > 0; left -= WINDOW) {
    out.push(Math.min(WINDOW, left));
  }
  return out;
};

export const ROG = { id: id(0xb001), name: "Nikki's ROG Strix", price: 18 };
export const DESKTOP = { id: id(0xb002), name: "Home desktop", price: 12 };
export const GONE = { id: id(0xb003), name: "Old laptop", price: 9 };

type Outcome = "running" | "completed" | "stopped" | "failed" | "lost";
interface Run {
  machine: typeof ROG;
  service: [name: string, running: string];
  startedAgoMs: number;
  minutes: number;
  outcome: Outcome;
  /** For a lost attempt, the minutes given back. */
  givenBackMinutes?: number;
}

const FINE_TUNE: Run["service"] = ["Fine-tune a model", "Fine-tuning"];
const RUN_CODE: Run["service"] = ["Run your code", "Running your code"];

/** Every attempt that ran, newest first. The first is running now, 18 minutes in. */
const runs: Run[] = [
  { machine: ROG, service: FINE_TUNE, startedAgoMs: 18 * MINUTE, minutes: 18, outcome: "running" },
  { machine: ROG, service: FINE_TUNE, startedAgoMs: HOUR + 41 * MINUTE, minutes: 41, outcome: "completed" },
  { machine: DESKTOP, service: FINE_TUNE, startedAgoMs: 20 * HOUR, minutes: 6, outcome: "completed" },
  {
    machine: ROG,
    service: RUN_CODE,
    startedAgoMs: DAY + 20 * HOUR,
    minutes: 30,
    outcome: "lost",
    givenBackMinutes: 4,
  },
  { machine: DESKTOP, service: RUN_CODE, startedAgoMs: 2 * DAY + 3 * HOUR, minutes: 33, outcome: "stopped" },
  { machine: ROG, service: FINE_TUNE, startedAgoMs: 3 * DAY, minutes: 29, outcome: "failed" },
  { machine: DESKTOP, service: RUN_CODE, startedAgoMs: 5 * DAY, minutes: 12, outcome: "completed" },
];

interface Settled {
  run: Run;
  sessionId: string;
  startedAt: string;
  entries: EarningsEntry[];
  givenBackPaise: number;
  earnedPaise: number;
  /** What the renter was charged for the settled minutes, less those given back. */
  chargedPaise: number;
}

let entryNumber = 0xc000;
const settled: Settled[] = runs.map((run, index) => {
  const sessionId = id(0xa000 + index);
  const startedMs = NOW.getTime() - run.startedAgoMs;
  // A running attempt has settled whole windows only; the rest is accrued and in "earned so far".
  const settledMinutes = run.outcome === "running" ? Math.floor(run.minutes / WINDOW) * WINDOW : run.minutes;
  let at = startedMs;
  const entries: EarningsEntry[] = windows(settledMinutes).map((minutes) => {
    at += minutes * MINUTE;
    return {
      id: id(entryNumber++),
      hostId: run.machine.id,
      machineName: run.machine.name,
      kind: "session_earning",
      label: run.service[0],
      serviceName: run.service[0],
      minutes,
      amountPaise: hostShare(minutes * run.machine.price),
      sessionId,
      payoutHeld: false,
      createdAt: iso(at),
    };
  });
  let givenBackPaise = 0;
  if (run.givenBackMinutes) {
    givenBackPaise = hostShare(run.givenBackMinutes * run.machine.price);
    entries.push({
      id: id(entryNumber++),
      hostId: run.machine.id,
      machineName: run.machine.name,
      kind: "lost_minutes_refunded",
      label: "Given back for lost time",
      serviceName: run.service[0],
      minutes: run.givenBackMinutes,
      amountPaise: -givenBackPaise,
      sessionId,
      payoutHeld: false,
      createdAt: iso(at + 3 * MINUTE),
    });
  }
  const credited = entries.filter((e) => e.amountPaise > 0).reduce((sum, e) => sum + e.amountPaise, 0);
  return {
    run,
    sessionId,
    startedAt: iso(startedMs),
    entries,
    givenBackPaise,
    earnedPaise: credited - givenBackPaise,
    chargedPaise: (settledMinutes - (run.givenBackMinutes ?? 0)) * run.machine.price,
  };
});

/** What the running attempt has earned so far: its settled windows, and the share of the minutes since. */
const runningRun = settled[0]!;
const accruedMinutes = runningRun.run.minutes % WINDOW;
export const earnedSoFar = runningRun.earnedPaise + hostShare(accruedMinutes * runningRun.run.machine.price);

const telemetryReading = (tempC: number, utilPct: number) => ({
  gpuUuid: "GPU-11111111-2222-3333-4444-555555555555",
  tempC,
  utilPct,
  vramUsedMb: 4_096 + utilPct * 40,
});

/** A GPU's last hour, a point a minute, oldest first: a steady job warming up, deterministic. */
export function telemetryOf(host: Host): Telemetry {
  if (!host.online) {
    return { now: null, lastHour: [] };
  }
  const busy = host.currentSession !== null && host.currentSession !== undefined;
  const lastHour = Array.from({ length: 60 }, (_, index) => ({
    at: iso(NOW.getTime() - (59 - index) * MINUTE),
    gpus: [telemetryReading(busy ? 55 + Math.floor(index / 4) : 38, busy ? 90 + (index % 8) : 3)],
  }));
  return { now: { at: iso(NOW.getTime()), gpus: lastHour.at(-1)!.gpus }, lastHour };
}

const gpu = (model: string, vramMb: number) => ({ model, vramMb, gone: false });
const listing = (price: number, temp = 85) => ({
  batchPricePaisePerMin: price,
  gpuTempCapC: temp,
  keepFreeGb: 20,
  pricePerHour: price * 60,
  currency: "INR",
});

const base = (machine: { id: string; name: string; price: number }): Host => ({
  id: machine.id,
  name: machine.name,
  status: "active",
  online: true,
  presence: "ONLINE",
  onlineSince: iso(Date.parse("2026-10-07T04:10:00Z")),
  lastSeenAt: iso(NOW.getTime()),
  paused: false,
  pausedUntil: null,
  agentVersion: "0.1.0",
  updateRequired: false,
  updateWaiting: false,
  newJobsStopped: false,
  mirroredNetwork: false,
  failedChecks: [],
  restartPending: false,
  currentSession: null,
  gpus: [gpu("NVIDIA GeForce RTX 4080 Laptop GPU", 12282)],
  listing: listing(machine.price),
  reliability: { label: "good", lowers: [] },
  createdAt: "2026-09-20T10:00:00Z",
});

/**
 * What 23 renters rated Nikki's ROG (ADR 0028): the average is the mean of these, to one decimal place, and the count
 * rounded down to a multiple of 5, as the control plane works them; a machine needs 5 ratings before one shows.
 */
export const ROG_STARS: number[] = [...Array<number>(16).fill(5), ...Array<number>(5).fill(4), 3, 2];
/** The quick tags those renters tapped, and how often: each shown from 5, rounded down to a multiple of 5. */
export const ROG_TAGS: Record<string, number> = {
  fast: 12,
  stable: 9,
  "started-quickly": 6,
  "as-described": 3,
};
const PROBLEMS = new Set(["slow", "disconnected", "slow-to-start", "not-as-described"]);
const fives = (count: number) => Math.floor(count / 5) * 5;
export const ratingOf = (
  stars: number[],
  tags: Record<string, number> = {},
): NonNullable<Host["rating"]> => ({
  averageStars: Math.round((stars.reduce((sum, star) => sum + star, 0) / stars.length) * 10) / 10,
  countAtLeast: fives(stars.length),
  stars: [5, 4, 3, 2, 1].map((row) => {
    const count = stars.filter((star) => star === row).length;
    return { stars: row, countAtLeast: count >= 5 ? fives(count) : 0 };
  }),
  tags: Object.entries(tags)
    .filter(([, count]) => count >= 5)
    .sort(([one, a], [other, b]) => b - a || one.localeCompare(other))
    .map(([tag, count]) => ({ tag, good: !PROBLEMS.has(tag), countAtLeast: fives(count) })),
});

/** Running a session and earning. */
export const hostRunning: Host = {
  ...base(ROG),
  rating: ratingOf(ROG_STARS, ROG_TAGS),
  uploadCapKbps: 25_000,
  currentSession: {
    serviceName: runningRun.run.service[0],
    runningLabel: runningRun.run.service[1],
    startedAt: runningRun.startedAt,
    earnedSoFarPaise: earnedSoFar,
    sessionId: runningRun.sessionId,
  },
};
/** Paused until 6 pm India time: 12:30 UTC. */
export const hostPaused: Host = {
  ...base(DESKTOP),
  gpus: [gpu("NVIDIA GeForce RTX 3060", 12288)],
  paused: true,
  pausedUntil: "2026-10-07T12:30:00.000Z",
};
export const hostIdle: Host = { ...base(ROG), id: id(0xb004), name: "Studio PC" };
export const hostOffline: Host = {
  ...base(DESKTOP),
  id: id(0xb005),
  name: "Spare laptop",
  online: false,
  presence: "OFFLINE",
  onlineSince: null,
  lastSeenAt: ago(3 * HOUR),
  // Lost two sessions with its app offline and failed a self-test; renters' reports counted too.
  reliability: {
    label: "fair",
    lowers: [
      { kind: "sessions_lost", count: 2 },
      { kind: "self_tests_failed", count: 1 },
      { kind: "reports", count: null },
    ],
  },
};
export const hostUpdate: Host = { ...base(ROG), id: id(0xb006), name: "Office PC", updateRequired: true };
/** Just added: connected, with no price yet, and waiting for our checks. */
export const hostNew: Host = {
  ...base(ROG),
  id: id(0xb007),
  name: "My new laptop",
  status: "pending",
  listing: null,
  onlineSince: ago(MINUTE),
  reliability: { label: "new", lowers: [] },
};
export const hosts = { hosts: [hostRunning, hostPaused] };

/** The names the app gives its checks, in the order it runs them (src/lib/hosting.ts SELF_TEST_CHECKS). */
const SELF_TEST_NAMES = [
  "distro_registered",
  "lockdown_config",
  "gpu_visible",
  "container_runtime",
  "runner",
  "scratch_encryption",
  "gpu_in_container",
  "lockdown",
  "network_lockdown",
  "disk",
  "storage_speed",
  "gpu_speed",
] as const;

const selfTestCheck = (name: string, passed = true) => ({
  name,
  passed,
  detail: passed ? `${name} found nothing wrong` : `${name} failed: it did not answer`,
  tookMs: 400,
});

const selfTestRun = (
  state: "running" | "passed" | "failed" | "refused" | "timed_out",
  checks: number,
  extra: { refused?: string; failedAt?: string } = {},
) => ({
  id: id(0xc001),
  state,
  requestedAt: ago(2 * MINUTE),
  byAdmin: false,
  checks: SELF_TEST_NAMES.slice(0, checks).map((name) => selfTestCheck(name, name !== extra.failedAt)),
  refused: extra.refused ?? null,
  finishedAt: state === "running" || state === "timed_out" ? null : ago(MINUTE),
});

/** GET /v1/hosts/{id}/self-test: the machine's newest run from the web app, and whether another can start. */
export const selfTestNever = {
  run: null,
  canRun: true,
  whyNot: null,
  usedToday: 0,
  perDay: 6,
  retryAt: null,
};
export const selfTestStarted = {
  run: selfTestRun("running", 0),
  canRun: false,
  whyNot: {
    code: "self-test-running",
    message: "A self-test is already running on this laptop. Wait for it to finish.",
  },
  usedToday: 1,
  perDay: 6,
  retryAt: null,
};
export const selfTestHalfWay = { ...selfTestStarted, run: selfTestRun("running", 5) };
export const selfTestPassed = {
  run: selfTestRun("passed", SELF_TEST_NAMES.length),
  canRun: true,
  whyNot: null,
  usedToday: 1,
  perDay: 6,
  retryAt: null,
};
export const selfTestFailed = {
  ...selfTestPassed,
  run: selfTestRun("failed", SELF_TEST_NAMES.length, { failedAt: "lockdown" }),
};
export const selfTestRefused = {
  ...selfTestPassed,
  run: selfTestRun("refused", 0, { refused: "session_running" }),
};
export const selfTestTimedOut = { ...selfTestPassed, run: selfTestRun("timed_out", 2) };
export const selfTestOffline = {
  ...selfTestNever,
  canRun: false,
  whyNot: {
    code: "host-offline",
    message: "This laptop isn't connected right now. Open IdleO on it, then try again.",
  },
};
export const selfTestBusy = {
  ...selfTestNever,
  canRun: false,
  whyNot: {
    code: "host-busy",
    message: "A renter's session is running on this laptop. The self-test can run when it ends.",
  },
};
export const selfTestLimit = {
  ...selfTestPassed,
  canRun: false,
  whyNot: {
    code: "self-test-limit",
    message: "This laptop has run its self-test 6 times in the last 24 hours. Try again later.",
  },
  usedToday: 6,
  retryAt: ago(-5 * HOUR),
};
export const noHosts = { hosts: [] };

/** Other hosts with the same GPU charge ₹9.00 to ₹12.00 an hour: 15 to 20 paise a minute (docs/design/hosting/price-phone.html). */
const band = (low: number, high: number, sampleSize: number) => ({
  lowPaisePerMin: low,
  highPaisePerMin: high,
  lowPerHour: low * 60,
  highPerHour: high * 60,
  currency: "INR",
  gstPercent: 0,
  sampleSize,
});
export const priceBand = band(15, 20, 4);
export const priceBandDefault = band(12, 20, 0);

/** The Windows app's latest release, as GET /v1/agent-releases/latest serves it once one is published (ADR 0034). */
export const latestRelease = {
  version: "0.2.0",
  setupSizeBytes: 6_812_345,
  manifest: "{}",
  signature: "",
  urls: {
    app: "https://storage.example.invalid/releases/stable/0.2.0/idleo-app-0.2.0.zip",
    distro: "https://storage.example.invalid/releases/stable/distro/idleo-distro-0.1.0.tar.gz",
    setup: "https://storage.example.invalid/releases/stable/0.2.0/IdleO-Setup.exe",
  },
};

/** What a machine ran, as GET /v1/hosts/{id}/sessions serves it, newest first. */
export function hostSessionsPage(machineId: string): { sessions: HostSession[]; nextCursor: null } {
  return {
    sessions: settled
      .filter((s) => s.run.machine.id === machineId)
      .map((s) => ({
        id: s.sessionId,
        serviceName: s.run.service[0],
        runningLabel: s.run.service[1],
        startedAt: s.startedAt,
        endedAt: s.run.outcome === "running" ? null : iso(Date.parse(s.startedAt) + s.run.minutes * MINUTE),
        minutes: s.run.minutes,
        earnedPaise: s.earnedPaise,
        givenBackPaise: s.givenBackPaise,
        chargedPaise: s.chargedPaise,
        feePaise: s.chargedPaise - s.earnedPaise,
        refundedAfterPaise: 0,
        outcome: s.run.outcome,
        internet: "package-sites" as const,
      })),
    nextCursor: null,
  };
}

/** Every earnings entry, newest first: one per settled window, and each giveback. */
export const earningsEntries: EarningsEntry[] = settled
  .flatMap((s) => s.entries)
  .sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id.localeCompare(a.id));

const IST_OFFSET = 5.5 * HOUR;
const istDate = (ms: number) => new Date(ms + IST_OFFSET).toISOString().slice(0, 10);
const net = (entries: EarningsEntry[]) => entries.reduce((sum, e) => sum + e.amountPaise, 0);

/** The week starts Monday 00:00 India time: Monday 5 October is 4 October 18:30 UTC. */
export const WEEK_STARTS_AT = "2026-10-04T18:30:00.000Z";

const weekEntries = earningsEntries.filter((e) => e.createdAt >= WEEK_STARTS_AT);
const rented = (entries: EarningsEntry[]) =>
  entries.reduce((sum, e) => sum + (e.amountPaise > 0 ? e.minutes : -e.minutes), 0);
const today = istDate(NOW.getTime());
const todayEntries = earningsEntries.filter((e) => istDate(Date.parse(e.createdAt)) === today);
const monthEntries = earningsEntries.filter(
  (e) => istDate(Date.parse(e.createdAt)).slice(0, 7) === today.slice(0, 7),
);

/** A period's line: a fifth on top for our share, and 120 W for each minute at ₹8 a unit. */
function takeHome(earned: number, minutes: number): OwnerEarnings["costs"]["today"] {
  const fee = Math.round(earned / 4);
  const electricity = Math.round((minutes * 120 * 800) / 60_000);
  return {
    renterPaidPaise: earned + fee,
    feePaise: fee,
    earnedPaise: earned,
    taxPaise: 0,
    electricityPaise: electricity,
    leftPaise: earned - electricity,
    wattHours: Math.round((minutes * 120) / 60),
    minutes,
    assumedMinutes: minutes,
  };
}

const costsOf = (periods: {
  today: [number, number];
  week: [number, number];
  month: [number, number];
}): OwnerEarnings["costs"] => ({
  pricePaisePerKwh: 800,
  suggested: true,
  restWatts: 40,
  assumedGpuWatts: 80,
  commissionPercent: 20,
  today: takeHome(...periods.today),
  week: takeHome(...periods.week),
  month: takeHome(...periods.month),
});

/** GET /v1/earnings: every figure a sum of the entries above. */
export const earnings: OwnerEarnings = {
  totalPaise: net(earningsEntries),
  weekStartsAt: WEEK_STARTS_AT,
  weekPaise: net(weekEntries),
  minutesRentedThisWeek: rented(weekEntries),
  todayPaise: net(todayEntries),
  monthPaise: net(monthEntries),
  rented: {
    today: rented(todayEntries),
    week: rented(weekEntries),
    month: rented(monthEntries),
    all: rented(earningsEntries),
  },
  busy: Array.from({ length: 30 }, (_, index) => {
    const date = istDate(NOW.getTime() - (29 - index) * DAY);
    const minutes = Math.max(
      0,
      rented(earningsEntries.filter((e) => istDate(Date.parse(e.createdAt)) === date)),
    );
    return { date, rentedMinutes: minutes, gpuPct: minutes === 0 ? null : 80 };
  }),
  days: Array.from({ length: 7 }, (_, index) => {
    const date = istDate(NOW.getTime() - (6 - index) * DAY);
    return {
      date,
      earnedPaise: net(earningsEntries.filter((e) => istDate(Date.parse(e.createdAt)) === date)),
    };
  }),
  machines: [ROG, DESKTOP, GONE].map((machine) => ({
    hostId: machine.id,
    name: machine.name,
    removed: machine === GONE,
    earnedPaise: net(earningsEntries.filter((e) => e.hostId === machine.id)),
  })),
  history: {
    entries: earningsEntries.slice(0, 20),
    nextCursor: earningsEntries.length > 20 ? "page-2" : null,
  },
  payoutsStart: "weekly",
  costs: costsOf({
    today: [net(todayEntries), rented(todayEntries)],
    week: [net(weekEntries), rented(weekEntries)],
    month: [net(monthEntries), rented(monthEntries)],
  }),
  // The last 8 weeks from Monday, each the sum of its entries; this week's is weekPaise.
  weeks: Array.from({ length: 8 }, (_, index) => {
    const startsAt = new Date(Date.parse(WEEK_STARTS_AT) - (7 - index) * 7 * DAY).toISOString();
    const endsAt = new Date(Date.parse(startsAt) + 7 * DAY).toISOString();
    return {
      startsAt,
      earnedPaise: net(earningsEntries.filter((e) => e.createdAt >= startsAt && e.createdAt < endsAt)),
    };
  }),
};

/** An owner who has machines and has earned nothing yet. */
export const noEarnings: OwnerEarnings = {
  totalPaise: 0,
  weekStartsAt: WEEK_STARTS_AT,
  weekPaise: 0,
  minutesRentedThisWeek: 0,
  todayPaise: 0,
  monthPaise: 0,
  rented: { today: 0, week: 0, month: 0, all: 0 },
  busy: earnings.busy.map((day) => ({ date: day.date, rentedMinutes: 0, gpuPct: null })),
  days: earnings.days.map((day) => ({ ...day, earnedPaise: 0 })),
  machines: [],
  history: { entries: [], nextCursor: null },
  payoutsStart: "weekly",
  costs: costsOf({ today: [0, 0], week: [0, 0], month: [0, 0] }),
  weeks: earnings.weeks.map((week) => ({ ...week, earnedPaise: 0 })),
};

/** Every machine above, by id, for a fake API that answers any of them. */
export const allHosts: Host[] = [hostRunning, hostPaused, hostIdle, hostOffline, hostUpdate, hostNew];
export const hostById = (hostId: string): Host | undefined => allHosts.find((host) => host.id === hostId);

/**
 * The same earnings after a renter's report was refunded out of this host's share, and with another session's earnings
 * held from payout while a report about it is open (ADR 0028): the refund is a negative entry of its own, labelled
 * "Refunded to renter", and only its host's part of the refund (the commission was spent first); every total is
 * still the sum of the entries.
 */
export function withReportRefund(): OwnerEarnings {
  const refunded = settled.find((s) => s.run.machine === DESKTOP && s.run.outcome === "completed")!;
  const held = settled.find((s) => s.run.outcome === "stopped")!;
  const last = refunded.entries.at(-1)!;
  const refund: EarningsEntry = {
    id: id(0xc900),
    hostId: refunded.run.machine.id,
    machineName: refunded.run.machine.name,
    kind: "refunded_to_renter",
    label: "Refunded to renter",
    serviceName: refunded.run.service[0],
    minutes: 0,
    amountPaise: -REFUND_SPLIT.fromHost,
    sessionId: refunded.sessionId,
    payoutHeld: false,
    createdAt: iso(Date.parse(last.createdAt) + 2 * HOUR),
  };
  const entries = [
    refund,
    ...earningsEntries.map((entry) =>
      entry.sessionId === held.sessionId ? { ...entry, payoutHeld: true } : entry,
    ),
  ].sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id.localeCompare(a.id));
  const inWeek = entries.filter((entry) => entry.createdAt >= WEEK_STARTS_AT);
  return {
    ...earnings,
    totalPaise: net(entries),
    weekPaise: net(inWeek),
    minutesRentedThisWeek: rented(inWeek),
    // The refund came off today's, this month's and the week's alike.
    todayPaise: net(entries.filter((entry) => istDate(Date.parse(entry.createdAt)) === today)),
    monthPaise: net(
      entries.filter((entry) => istDate(Date.parse(entry.createdAt)).slice(0, 7) === today.slice(0, 7)),
    ),
    days: earnings.days.map((day) => ({
      ...day,
      earnedPaise: net(entries.filter((entry) => istDate(Date.parse(entry.createdAt)) === day.date)),
    })),
    machines: earnings.machines.map((machine) => ({
      ...machine,
      earnedPaise: net(entries.filter((entry) => entry.hostId === machine.hostId)),
    })),
    history: { entries: entries.slice(0, 20), nextCursor: entries.length > 20 ? "page-2" : null },
  };
}

/**
 * A laptop asking to be linked (ADR 0032): what its agent said of itself, 9 minutes 41 seconds before the link runs out.
 * The suggested price for its GPU is `priceBandDefault`: 12 to 20 paise a minute, so the page prefills 16.
 */
export const LINK_ID = "01a14b00-0000-7000-8000-00000000f001";
export const hostLink: HostLink = {
  id: LINK_ID,
  machineName: "ASUS ROG Strix",
  os: "windows",
  agentVersion: "0.1.0",
  gpus: [{ model: "NVIDIA GeForce RTX 4080 Laptop GPU", vramMb: 12282 }],
  state: "pending",
  expiresAt: iso(NOW.getTime() + 9 * MINUTE + 41_000),
  hostId: null,
  awaitsActivation: true,
};
/** The same link once its owner approved it: the machine it made is `hostNew`, pending. */
export const hostLinkApproved: HostLink = { ...hostLink, state: "approved", hostId: hostNew.id };

/** GET /v1/demand (ADR 0058): bookings an 8 GB GPU could run, by hour in India, the evening busiest; totals add up. */
const DEMAND_ASKED = [0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 2, 3, 2, 2, 2, 3, 4, 6, 8, 9, 7, 4, 1];
const DEMAND_UNMET = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 3, 2, 1, 0];
export const demand = {
  vramMb: 8188,
  days: 28,
  asked: DEMAND_ASKED.reduce((sum, n) => sum + n, 0),
  served: DEMAND_ASKED.reduce((sum, n) => sum + n, 0) - DEMAND_UNMET.reduce((sum, n) => sum + n, 0),
  unmet: DEMAND_UNMET.reduce((sum, n) => sum + n, 0),
  enough: true,
  hours: DEMAND_ASKED.map((asked, hour) => ({
    hour,
    asked,
    served: asked - DEMAND_UNMET[hour]!,
    unmet: DEMAND_UNMET[hour]!,
    minutes: (asked - DEMAND_UNMET[hour]!) * 45,
  })),
  laptops: 3,
};

/** Too few bookings to show a pattern. */
export const demandThin = {
  ...demand,
  asked: 3,
  served: 3,
  unmet: 0,
  enough: false,
  hours: demand.hours.map((hour) => ({
    ...hour,
    asked: hour.hour === 20 ? 3 : 0,
    served: hour.hour === 20 ? 3 : 0,
    unmet: 0,
  })),
};
