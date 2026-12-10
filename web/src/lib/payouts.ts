/**
 * The words for a host's payouts (ADR 0040), in one place: each RazorpayX status as the host reads it, and why the next
 * payout can't be made. A test checks every status the API names has words.
 */
export const PAYOUT_STATUS: Record<string, { label: string; tone: "running" | "danger" | "plain" }> = {
  created: { label: "Sending", tone: "plain" },
  queued: { label: "Queued", tone: "plain" },
  pending: { label: "Waiting", tone: "plain" },
  processing: { label: "On its way", tone: "plain" },
  processed: { label: "Paid", tone: "running" },
  failed: { label: "Didn't go through", tone: "danger" },
  rejected: { label: "Didn't go through", tone: "danger" },
  cancelled: { label: "Didn't go through", tone: "danger" },
  reversed: { label: "Sent back by your bank", tone: "danger" },
};

export function payoutStatus(status: string) {
  return PAYOUT_STATUS[status] ?? { label: status, tone: "plain" as const };
}

/** Why the next payout can't be made, and the link that fixes it. */
export const BLOCKED: Record<string, string> = {
  "payouts-off": "Payouts aren't on yet. Your earnings are kept until they are.",
  "no-pan": "Add your PAN and a UPI ID to be paid.",
  "pan-in-review": "We're checking your PAN.",
  "no-upi": "Add a UPI ID to be paid.",
  "upi-in-review": "We're checking your UPI ID's name.",
  "upi-suspect": "A payout came back. Check your UPI ID again.",
  // Outside India (ADR 0066), how the host's account at Stripe stands.
  "no-account": "Set up payouts with Stripe.",
  started: "Finish your Stripe setup.",
  in_review: "Stripe is checking your details.",
  needs_more: "Stripe needs more from you.",
  "on-hold": "Your UPI ID changed recently, so payouts wait 48 hours.",
};

export function blockedWords(blockedBy: string | null | undefined): string | null {
  return blockedBy ? (BLOCKED[blockedBy] ?? "Check your payout details.") : null;
}

/** The next payout's day, as `day` writes it; no day is promised while payouts are off. */
export function nextPayoutDay(
  summary: { blockedBy?: string | null; nextPayoutAt: string },
  day: (at: string) => string,
): string {
  return summary.blockedBy === "payouts-off" ? "Not yet" : day(summary.nextPayoutAt);
}

/** "name@bank": RazorpayX's rule for a UPI ID, letters, digits, dots and hyphens with one @, 3 to 100 long. */
export const UPI_SHAPE = /^[A-Za-z0-9.-]{1,98}@[A-Za-z0-9.-]{1,98}$/;
