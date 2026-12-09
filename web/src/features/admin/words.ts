import { formatMoney } from "@/lib/money";
import { readable } from "@/lib/states";

/**
 * What the console shows for a code (ADR 0057): a state, a ledger account, a reason. No code goes on a screen as it is. A
 * test reads every code the database's own rules allow, so a new one needs its words here in the same change; a code
 * from outside (a bank's reason for a return, Razorpay's for a chargeback) that isn't listed is turned into plain words.
 */
export const WORDS: Record<string, string> = {
  promotions: "Promotions",
  bank: "Bank",
  bank_account_closed: "Bank account closed",
  CANCELLED: "Cancelled",
  COMPLETED: "Completed",
  ENDED_REFUNDED: "Ended and refunded",
  FAILED: "Failed",
  FINISHING: "Finishing",
  HOST_LOST: "Host lost",
  MATCHED: "Matched",
  NO_HOST_FREE: "No host free",
  PROVISIONING: "Starting up",
  REQUESTED: "Waiting for a host",
  RUNNING: "Running",
  agent_only: "Agent only",
  agent_versions: "Agent versions",
  authorized_not_captured: "Authorised, not captured",
  awaiting_confirmation: "Awaiting confirmation",
  captured_not_credited: "Captured, not credited",
  chargeback_losses: "Chargeback losses",
  charged_wrong: "Charged wrongly",
  connection_drops: "Connection drops",
  credit_exhausted: "Credit ran out",
  credit_note: "Credit note",
  didnt_start: "Didn't start",
  disputes_frozen: "Frozen for disputes",
  earnings_forfeited: "Earnings forfeited",
  failed_download: "Download failed",
  failed_verify: "Verification failed",
  fee_correction: "Fee correction",
  free_credit_expired: "Free credit expired",
  gateway_clearing: "Gateway clearing",
  gateway_fees: "Gateway fees",
  fx_clearing: "Currency clearing",
  fx_margin: "Conversion margin",
  sales_tax: "Sales tax outside India",
  goodwill_credit: "Goodwill credit",
  gst_input_credit: "GST input credit",
  gst_on_unused_credit: "GST on unused credit",
  host_misconduct: "Host misconduct",
  host_payable: "Owed to hosts",
  host_receivable: "Owed by hosts",
  host_stopped: "Stopped by the host",
  in_progress: "In progress",
  known_difference: "Known difference",
  late_report: "Late report",
  lease_only: "Lease only",
  max_spend_reached: "Spend limit reached",
  mining_pattern: "Mining pattern",
  missing_ours: "Missing on our side",
  missing_theirs: "Missing on their side",
  name_mismatch: "Name doesn't match",
  not_checked: "Not checked",
  not_refunded: "Not refunded",
  operator_stopped: "Stopped by an operator",
  over_limit: "Over the limit",
  password_cracker: "Password cracker",
  payout_paid: "Payout paid",
  payout_returned: "Payout returned",
  payout_reversed: "Payout reversed",
  payouts_in_flight: "Payouts in flight",
  payouts_paid: "Payouts paid",
  platform_revenue: "Platform revenue",
  pool_lookup: "Mining pool lookup",
  process_hash: "Process hash",
  process_name: "Process name",
  refunds_pending: "Refunds pending",
  renter_purchased: "Bought credit",
  renter_stopped: "Stopped by the renter",
  renter_wallet: "Free credit",
  report_refund: "Report refund",
  rolled_back: "Rolled back",
  settled_later: "Settled later",
  tax_cgst: "CGST",
  tax_igst: "IGST",
  tax_invoice: "Tax invoice",
  tax_sgst: "SGST",
  tds_payable: "TDS payable",
  topped_up: "Topped up",
  unexpected_fee: "Unexpected fee",
  usage_invoice: "Usage invoice",
  write_off: "Write-off",
  write_offs: "Write-offs",
  wrong_output: "Wrong output",
  // Why a session moved from one state to the next, and why it ended (api/endings.json is the renter's words for those).
  matched: "Matched",
  offer_accepted: "Offer accepted",
  offer_declined: "Offer declined",
  offer_expired: "Offer expired",
  offers_exhausted: "Every offer declined",
  start_sent: "Start sent",
  started: "Started",
  start_failed: "Start failed",
  start_timeout: "Didn't start in time",
  job_succeeded: "Job succeeded",
  job_failed: "Job failed",
  oom_killed: "Out of memory",
  out_of_memory: "Out of memory",
  outputs_complete: "Outputs complete",
  outputs_missing: "Outputs missing",
  outputs_upload_failed: "Outputs didn't upload",
  lease_lapsed: "Lease lapsed",
  lease_expired: "Lease expired",
  lease_expired_on_host: "Lease expired on the laptop",
  missing_after_reconnect: "Gone when the laptop came back",
  host_lost_repeatedly: "Host lost too many times",
  no_candidate: "No host free",
  no_host_for_rematch: "No other host free",
  insufficient_credit: "Not enough credit",
  abuse_stopped: "Stopped for abuse",
  renter_cancelled: "Cancelled by the renter",
  input_unavailable: "Input unavailable",
  input_unreadable: "Input unreadable",
  image_pull_failed: "Image didn't download",
  image_pull_timed_out: "Image download timed out",
  image_blocked: "Image blocked",
  sandbox_not_ready: "Sandbox not ready",
  scratch_full: "Disk full",
  storage_failed: "Storage failed",
  timed_out: "Timed out",
  runner_failed: "Job runner failed",
  no_runner: "No job runner",
  max_runtime_exceeded: "Longest run reached",
  // A self-test's checks, and why an install stopped (api/install-reasons.json).
  distro_registered: "IdleO's Linux installed",
  lockdown_config: "Lockdown settings",
  gpu_visible: "GPU visible",
  container_runtime: "Containers start",
  scratch_encryption: "Disk encryption",
  gpu_in_container: "GPU in a container",
  network_lockdown: "Network lockdown",
  storage_speed: "Storage speed",
  driver_too_old: "Driver too old",
  windows_too_old: "Windows too old",
  virtualization_off: "Virtualization off",
  no_rtx_gpu: "No RTX GPU",
  no_nvidia_gpu: "No NVIDIA GPU",
  not_enough_disk: "Not enough disk",
  windows_s_mode: "Windows in S mode",
  arm_laptop: "ARM laptop",
  on_battery: "On battery",
  antivirus_blocked: "Blocked by antivirus",
  cant_reach_idleo: "Can't reach IdleO",
};

/** A code in words; a sentence with codes in it, its codes in words. */
export function word(code: string): string {
  const known = WORDS[code];
  if (known !== undefined) {
    return known;
  }
  // A code and what it was about: `driver_too_old:531.79`.
  const about = /^([a-z0-9]+(?:_[a-z0-9]+)*):(\S+)$/.exec(code);
  if (about) {
    return `${word(about[1]!)}: ${word(about[2]!)}`;
  }
  if (/^[A-Z0-9]+(_[A-Z0-9]+)*$/.test(code) || /^[a-z0-9]+(_[a-z0-9]+)+$/.test(code)) {
    const spaced = code.replaceAll("_", " ").toLowerCase();
    return spaced.charAt(0).toUpperCase() + spaced.slice(1);
  }
  return code.replace(
    /\b([a-z0-9]+(?:_[a-z0-9]+)+)\b(:(?=\S))?/g,
    (_, found: string, about?: string) =>
      `${(WORDS[found] ?? found.replaceAll("_", " ")).replace(/^[A-Z](?=[a-z])/, (first) => first.toLowerCase())}${about ? ": " : ""}`,
  );
}

// Records in words (web/DESIGN.md "Formats"): an action's code, a change's fields and values, ids inside a sentence.
// The codes stay where an admin types them (the Audit's Action filter) and in each one's tooltip.

const UUID = /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi;

/** Whole ids in a sentence, each cut to its last eight characters ("user …00000001"), as the console's ids show. */
export const shortIds = (text: string) => text.replace(UUID, (id) => `…${id.slice(-8)}`);

/** An action's code in words: `host.activate` reads "Host: activate", `credit.grant` "Credit: grant". */
export function actionWords(code: string): string {
  const [what = "", ...verb] = code.split(".");
  const object = readable(what.replaceAll("-", " "));
  return verb.length === 0 ? object : `${object}: ${verb.join(" ").replaceAll(/[-_]/g, " ")}`;
}

/** A field's name in words: `amountPaise` reads "Amount", `suspension_cause` "Suspension cause". */
const fieldWords = (field: string) =>
  readable(
    field
      .replace(/Paise$/, "")
      .replaceAll(/([a-z])([A-Z])/g, "$1 $2")
      .replaceAll(/[-_]/g, " "),
  );

function valueWords(field: string, value: unknown, currency = "INR"): string {
  if (value === null || value === undefined || value === "") {
    return "none";
  }
  if (typeof value === "number" && field.endsWith("Paise")) {
    return formatMoney(value, currency);
  }
  if (typeof value === "boolean") {
    return value ? "yes" : "no";
  }
  if (typeof value === "string") {
    return shortIds(value.replaceAll("_", " ").toLowerCase());
  }
  if (typeof value === "number") {
    return value.toLocaleString("en-IN");
  }
  return Array.isArray(value) ? `${value.length} items` : "changed";
}

/** A record's fields, as the Audit keeps them before and after an action: "Status: pending; Paused: no". */
export function changeWords(value: Record<string, unknown> | null | undefined): string {
  if (!value) {
    return "—";
  }
  const currency = typeof value.currency === "string" ? value.currency : undefined;
  const parts = Object.entries(value).map(
    ([field, each]) => `${fieldWords(field)}: ${valueWords(field, each, currency)}`,
  );
  return parts.length === 0 ? "—" : parts.join("; ");
}

// An approval asked for before its changes said their currency: the rupee was the only one.
const RUPEES_CHANGE = /^(free credit|refund)\b/;

/** One value of an approval's change: money in its currency where the change is money, words otherwise. */
export function approvalValue(change: { what: string; currency?: string | null }, value: unknown): string {
  const currency = change.currency ?? (RUPEES_CHANGE.test(change.what) ? "INR" : null);
  return typeof value === "number" && currency !== null
    ? formatMoney(value, currency)
    : valueWords("", value);
}
