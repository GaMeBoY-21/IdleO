import { dateFormat, dateFormatParts } from "./region";
import { checkTitles } from "./laptop-checks";
import type { components } from "@/api/schema.gen";
import { formatMoney } from "@/lib/money";
import { formatDateTime } from "@/lib/time";

type Host = components["schemas"]["HostResponse"];

/**
 * What an owner works out on their own screens (ADR 0023), all in integer paise: what they keep of a price, the
 * pause choices as times where they are, the countdown of an enrolment code and how a machine's state reads.
 */

/**
 * The platform's share of what a session is charged, in percent. It mirrors the control plane's
 * `billing.commission-percent` (application.yaml), the way Book's GPU memory rule mirrors the server's (vram.ts): the
 * API doesn't send it, and src/lib/hosting.test.ts pins it. The host's share is rounded down, as a settlement rounds it.
 */
export const COMMISSION_PERCENT = 20;

/**
 * How a host's price moves, in minor units an hour (ADR 0066): in rupees ₹0.60 at a time, a paisa a minute, up to ₹600; in
 * another currency a step of about a twelfth of what similar laptops ask, as a round figure, up to a hundred times that.
 */
export type PriceSteps = { step: number; max: number };

export const RUPEE_STEPS: PriceSteps = { step: 60, max: 60_000 };

export function priceSteps(currency: string, typicalLow: number | undefined): PriceSteps {
  if (currency === "INR") {
    return RUPEE_STEPS;
  }
  const twelfth = Math.max(1, (typicalLow ?? 12) / 12);
  const ten = 10 ** Math.floor(Math.log10(twelfth));
  const step = Math.max(1, ([5, 2, 1].find((round) => round * ten <= twelfth) ?? 1) * ten);
  return { step, max: step * 1_000 };
}

/** One step up or down, never past either end. */
export const stepPrice = (perHour: number, direction: 1 | -1, { step, max }: PriceSteps): number =>
  Math.min(max, Math.max(step, perHour + direction * step));

/** The hours an owner can ask about, as the hours of the day they cover. */
export const HOURS_OFFERED = [
  { id: "evening", label: "Evenings, 6 pm to midnight", from: 18, to: 24 },
  { id: "night", label: "Nights, midnight to 8 am", from: 0, to: 8 },
  { id: "day", label: "Days, 9 am to 6 pm", from: 9, to: 18 },
  { id: "all", label: "All day and night", from: 0, to: 24 },
];

/**
 * What a week of those hours might bring (ADR 0107), from real bookings only: the time that bookings asked in those hours ran,
 * a week, shared equally between the laptops that could run them, at this price less our share. An estimate.
 */
export function weekEstimate(
  demand: { days: number; laptops: number; hours: { hour: number; asked: number; minutes: number }[] },
  hours: { from: number; to: number },
  perHour: number,
) {
  const chosen = demand.hours.filter((hour) => hour.hour >= hours.from && hour.hour < hours.to);
  const weeks = demand.days / 7;
  const minutes = chosen.reduce((sum, hour) => sum + hour.minutes, 0) / weeks / Math.max(1, demand.laptops);
  return {
    asked: Math.round(chosen.reduce((sum, hour) => sum + hour.asked, 0) / weeks),
    keep: Math.floor((youKeep(perHour).keep * minutes) / 60),
  };
}

/** What a price pays the host in an hour, what they keep of it and the platform's fee: minor units, never fractions. */
export function youKeep(perHour: number): { perHour: number; keep: number; fee: number } {
  const keep = Math.floor((perHour * (100 - COMMISSION_PERCENT)) / 100);
  return { perHour, keep, fee: perHour - keep };
}

/**
 * What renters pay in an hour for a price (ADR 0039): the price, plus GST at `gstPercent` once the platform charges it,
 * rounded half up to the paisa as the control plane's `Gst.taxOn` does. The host keeps a share of the price before GST
 * (youKeep), so turning GST on changes what renters pay and never what the host earns.
 */
export function renterPays(perHour: number, gstPercent: number): number {
  return perHour + (gstPercent > 0 ? Math.floor((perHour * gstPercent + 50) / 100) : 0);
}

/**
 * What the self-test checks, in the words an owner reads, in the order the app runs them. A requested run shows all of
 * these from the start, each waiting until its result arrives, so the list never grows under the person's eyes.
 */
export const SELF_TEST_CHECKS: ReadonlyArray<readonly [name: string, label: string]> = [
  ["distro_registered", "IdleO's Linux is installed"],
  ["lockdown_config", "Its settings keep jobs away from your files"],
  ["gpu_visible", "Your GPU is visible inside it"],
  ["container_runtime", "Containers can start"],
  ["runner", "The job runner is ready"],
  ["scratch_encryption", "Job disks are encrypted"],
  ["gpu_in_container", "A job can use your GPU"],
  ["lockdown", "Jobs can't reach your computer"],
  ["network_lockdown", "Jobs can't reach your home network"],
  ["disk", "There's enough free disk"],
  ["storage_speed", "The line to IdleO's storage is fast enough"],
  ["gpu_speed", "How fast your GPU calculates"],
];

/** Why the app wouldn't run a requested self-test, from its code. */
export function selfTestRefusal(code: string | null | undefined): string {
  return code === "session_running"
    ? "A renter's session started, so it didn't run."
    : "One was already running.";
}

/**
 * How reliable a machine has been, in a word and what holds it down (the control plane's host score). `lowers` comes
 * from the server as kinds; a count is how many in the last 30 days. Never says who reported, or that an admin did.
 */
export function reliabilityWord(label: Host["reliability"]["label"]): string {
  return label === "good" ? "Good" : label === "fair" ? "Fair" : "New";
}

export function reliabilityLowers(lowers: Host["reliability"]["lowers"]): string[] {
  return lowers.map((entry) => {
    const count = entry.count ?? 0;
    switch (entry.kind) {
      case "sessions_lost":
        return count === 1
          ? "1 session lost in the last 30 days."
          : `${count} sessions lost in the last 30 days.`;
      case "self_tests_failed":
        return count === 1
          ? "1 failed self-test in the last 30 days."
          : `${count} failed self-tests in the last 30 days.`;
      default:
        return "Renters' reports counted against it.";
    }
  });
}

/**
 * What would raise a machine's score (ADR 0058), plainly: the other side of each thing that lowers it, or, for a new
 * one, what makes it rise at all.
 */
export function reliabilityRaisers(reliability: Host["reliability"]): string[] {
  if (reliability.label === "new") {
    return ["Finished sessions and a passed self-test raise it."];
  }
  const raisers = reliability.lowers.map((entry) =>
    entry.kind === "sessions_lost"
      ? "Keep it online through each session."
      : entry.kind === "self_tests_failed"
        ? "Fix what its self-test found, then run it again."
        : "Sessions without a report raise it again.",
  );
  return raisers.length > 0 ? raisers : ["Nothing holds it down."];
}

/** The temperature limit's range, as the API takes it. */
export const TEMP_MIN = 60;
export const TEMP_MAX = 95;
/** The disk kept free for the owner, in GB, as the API takes it. */
export const KEEP_FREE_MIN = 10;
export const KEEP_FREE_MAX = 500;

const DAY_MS = 86_400_000;
const HOUR_MS = 60 * 60_000;
const TONIGHT_HOUR = 18;
const MORNING_HOUR = 8;

const parts = /* @__PURE__ */ dateFormatParts();

/** The moment of `hour` o'clock where the owner is, on the calendar day `days` after the one `now` falls on there (ADR 0066). */
function at(now: number, days: number, hour: number): number {
  const there = parts(now);
  const wanted = Date.UTC(there.year, there.month - 1, there.day + days, hour);
  // What the clock there says at `wanted`, less what it should: the zone's offset then, whatever the season.
  const offset = (moment: number) => {
    const said = parts(moment);
    return Date.UTC(said.year, said.month - 1, said.day, said.hour, said.minute) - moment;
  };
  const first = wanted - offset(wanted);
  return wanted - offset(first);
}

export interface PauseChoice {
  id: "resume" | "hour" | "tonight" | "morning";
  label: string;
  /** When the pause ends, as the API takes it; null to pause until the owner resumes. */
  until: string | null;
}

/**
 * How long a pause may last (web/DESIGN.md "Overview"): until I resume, 1 hour, until tonight (6 pm where the owner is; not
 * offered once it's past) and until tomorrow morning (8 am). Each is well inside the API's 7 days.
 */
export function pauseChoices(now: number): PauseChoice[] {
  const choices: PauseChoice[] = [{ id: "resume", label: "Until I resume", until: null }];
  choices.push({ id: "hour", label: "1 hour", until: new Date(now + HOUR_MS).toISOString() });
  const tonight = at(now, 0, TONIGHT_HOUR);
  if (tonight > now + HOUR_MS) {
    choices.push({ id: "tonight", label: "Until tonight", until: new Date(tonight).toISOString() });
  }
  const morning = at(now, 0, MORNING_HOUR);
  choices.push({
    id: "morning",
    label: "Until tomorrow morning",
    until: new Date(morning > now + HOUR_MS ? morning : at(now, 1, MORNING_HOUR)).toISOString(),
  });
  return choices;
}

const clock = /* @__PURE__ */ dateFormat({ hour: "numeric", minute: "2-digit" });
const weekday = /* @__PURE__ */ dateFormat({ weekday: "short" });

/** "6 pm", "8:30 am", and with the day when it isn't today there: "Wed 8 am". */
export function formatPauseEnd(until: string, now: number): string {
  const time = clock(until).replace(":00", "").toLowerCase();
  const sameDay = at(now, 0, 0) === at(new Date(until).getTime(), 0, 0);
  return sameDay ? time : `${weekday(until)} ${time}`;
}

/** A time within the week as "Wed 8 am"; one further off with its date, as a weekday alone would mislead. */
const maintenanceWhen = (at: string, now: number): string =>
  new Date(at).getTime() - now < 6 * DAY_MS ? formatPauseEnd(at, now) : formatDateTime(at);

/** Planned maintenance in words, while it is ahead or on; null when there's none. */
export function maintenanceLine(host: Host, now: number): string | null {
  const { maintenanceFrom: from, maintenanceUntil: until } = host;
  if (!from || (until && new Date(until).getTime() <= now)) {
    return null;
  }
  if (new Date(from).getTime() > now) {
    return until
      ? `No new jobs from ${maintenanceWhen(from, now)} until ${maintenanceWhen(until, now)}.`
      : `No new jobs from ${maintenanceWhen(from, now)}, until you end it.`;
  }
  return until
    ? `No new jobs until ${maintenanceWhen(until, now)}.`
    : "No new jobs until you end maintenance.";
}

/** An enrolment code's countdown, "58:12", or null once it has expired. */
export function formatCountdown(expiresAt: string, now: number): string | null {
  const seconds = Math.floor((new Date(expiresAt).getTime() - now) / 1000);
  if (seconds <= 0) {
    return null;
  }
  const minutes = Math.floor(seconds / 60);
  return `${String(minutes).padStart(2, "0")}:${String(seconds % 60).padStart(2, "0")}`;
}

export type MachineKind =
  "running" | "paused" | "update" | "unknown" | "offline" | "pending" | "suspended" | "idle";

export interface MachineState {
  kind: MachineKind;
  /** A word or two: the state chip. */
  label: string;
  /** The line under the machine's name. */
  detail: string;
  /** Whether the machine is earning or can be offered work now: its dot is lit. */
  active: boolean;
}

/**
 * A machine's state in words (web/DESIGN.md "Overview"). One state at a time: a session that's running comes first
 * (a paused machine finishes it), then a pause, then an agent that must update, then a status we can't read just now
 * (never shown as offline: the laptop is likely fine), then offline, then one whose owner must change WSL's network back,
 * then a machine that hasn't been activated, a suspended one, and at last idle.
 */
export function machineState(host: Host, now: number): MachineState {
  const gpu = host.gpus.find((candidate) => !candidate.gone);
  if (host.emergencyStoppedAt) {
    return { kind: "paused", label: "Stopped", detail: "Stopped until you turn it back on", active: false };
  }
  if (host.currentSession) {
    return {
      kind: "running",
      label: "Running a session",
      detail: `Running a session · earning ${formatMoney(host.currentSession.earnedSoFarPaise)} so far${
        host.paused ? " · paused after it" : ""
      }`,
      active: true,
    };
  }
  if (host.maintenanceFrom && new Date(host.maintenanceFrom).getTime() <= now) {
    return {
      kind: "paused",
      label: "Maintenance",
      detail: maintenanceLine(host, now) ?? "Maintenance",
      active: false,
    };
  }
  if (host.paused) {
    const until = host.pausedUntil ? formatPauseEnd(host.pausedUntil, now) : null;
    return {
      kind: "paused",
      label: "Paused",
      detail: until ? `Paused until ${until}` : "Paused until you resume",
      active: false,
    };
  }
  if (host.updateRequired) {
    return {
      kind: "update",
      label: "Update needed",
      // Why, in the control plane's words (ADR 0094).
      detail: host.updateNotice ?? "Update the host app to get work",
      active: false,
    };
  }
  if (host.failedChecks.length > 0) {
    return {
      kind: "update",
      label: "A check failed",
      detail: `No new jobs until it passes: ${checkTitles(host.failedChecks)}`,
      active: false,
    };
  }
  if (host.status === "suspended") {
    return { kind: "suspended", label: "Suspended", detail: "Suspended by IdleO. Contact us", active: false };
  }
  if (host.newJobsStopped) {
    return {
      kind: "suspended",
      label: "Jobs stopped",
      detail: "No new jobs, and your earnings wait, while we check this laptop",
      active: false,
    };
  }
  if (host.presence === "UNKNOWN") {
    return { kind: "unknown", label: "Status unknown", detail: "Status unknown, checking…", active: false };
  }
  if (!host.online) {
    return {
      kind: "offline",
      label: "Offline",
      detail: gpu ? `Offline · ${gpuLine(gpu)}` : "Offline · waiting for the host app",
      active: false,
    };
  }
  if (host.mirroredNetwork) {
    return {
      kind: "update",
      label: "Fix needed",
      detail: "No new jobs: turn off WSL's mirrored networking",
      active: false,
    };
  }
  if (host.status !== "active") {
    return { kind: "pending", label: "Checking", detail: "Online · waiting for our checks", active: false };
  }
  return { kind: "idle", label: "Idle", detail: gpu ? `Idle · ${gpuLine(gpu)}` : "Idle", active: true };
}

function gpuLine(gpu: { model: string; vramMb: number }): string {
  const name = gpu.model
    .replace(/^NVIDIA\s+/i, "")
    .replace(/^GeForce\s+/i, "")
    .replace(/\s+GPU$/i, "");
  return `${name} · ${Math.round(gpu.vramMb / 1024)} GB`;
}

/** A day's bar in the chart: its height as a share of the busiest day, 0 to 100, whole percent. */
export function barPercent(earned: number, busiest: number): number {
  if (busiest <= 0 || earned <= 0) {
    return 0;
  }
  return Math.max(4, Math.round((earned * 100) / busiest));
}

/** "41 min", "2 h 04 min", "1 h": minutes as a person reads them, whole, never seconds. */
export function formatMinutes(minutes: number): string {
  if (minutes < 60) {
    return `${minutes} min`;
  }
  const rest = minutes % 60;
  return rest === 0
    ? `${Math.floor(minutes / 60)} h`
    : `${Math.floor(minutes / 60)} h ${String(rest).padStart(2, "0")} min`;
}

type HostSession = components["schemas"]["HostSession"];

/** How an attempt on a machine ended, in an owner's words, and what to expect from the money. */
export function outcomeLabel(session: Pick<HostSession, "outcome" | "givenBackPaise">): string {
  switch (session.outcome) {
    case "running":
      return "Running";
    case "completed":
      return "Completed";
    case "stopped":
      return "Stopped by the renter";
    case "failed":
      return "Failed";
    case "lost":
      return session.givenBackPaise > 0
        ? `Lost, ${formatMoney(session.givenBackPaise)} given back`
        : "Lost, nothing to give back";
    default:
      return session.outcome.charAt(0).toUpperCase() + session.outcome.slice(1);
  }
}

/**
 * The machine page's words for its host app (ADR 0034): its version, and whether it needs an update to get work, or
 * has one waiting that it installs when it's idle.
 */
export function appLine(host: Pick<Host, "agentVersion" | "updateRequired" | "updateWaiting">): string {
  if (host.updateRequired) {
    return "host app needs an update";
  }
  const version = host.agentVersion ? `host app ${host.agentVersion}` : "host app";
  return host.updateWaiting ? `${version} · updating when idle` : `${version} · up to date`;
}

/** "v0.2.0 · 9.8 MB": the Download button's version and the setup program's size. */
export function releaseLine(release: { version: string; setupSizeBytes: number }): string {
  return `v${release.version} · ${(release.setupSizeBytes / 1_000_000).toFixed(1)} MB`;
}
