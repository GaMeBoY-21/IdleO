import { ApiError } from "@/api/errors";
import { AuthError } from "@/auth";

/**
 * What went wrong with a phone code, and what to do next (web/DESIGN.md principle 4). Whatever the number is, the words
 * are the same, so nobody learns from them whether it has an account (ADR 0068).
 */
export type PhoneTrouble =
  | "wrong-code"
  | "code-expired"
  | "too-many-tries"
  | "codes-paused"
  | "region-not-open"
  | "invalid-phone"
  | "robot-check"
  | "network"
  | "unknown";

export const PHONE_MESSAGES: Record<PhoneTrouble, string> = {
  "wrong-code": "That code isn't right. Check the text we sent and try again.",
  "code-expired": "That code has expired. Send a new one.",
  "too-many-tries": "That's too many codes or tries for now. Wait an hour, or use Google or email.",
  "codes-paused": "We can't send phone codes just now. Use Google or email for now.",
  "region-not-open": "We can't send codes to numbers in that country yet. Use Google or email.",
  "invalid-phone": "That doesn't look like a phone number. Check it and try again.",
  "robot-check": "We couldn't check this browser, so no code was sent. Reload the page and try again.",
  network: "We couldn't reach the sign-in service. Check your connection and try again.",
  unknown: "Something went wrong sending the code. Try again, or use Google or email.",
};

export function phoneTrouble(error: unknown): PhoneTrouble {
  if (error instanceof ApiError) {
    switch (error.type) {
      case "/problems/phone-codes-paused":
        return "codes-paused";
      case "/problems/country-not-open":
        return "region-not-open";
      case "/problems/rate-limited":
        return "too-many-tries";
      case "/problems/validation-failed":
        return "invalid-phone";
      default:
        return "unknown";
    }
  }
  if (error instanceof AuthError) {
    switch (error.code) {
      case "wrong-code":
      case "code-expired":
      case "too-many-tries":
      case "codes-paused":
      case "region-not-open":
      case "invalid-phone":
      case "robot-check":
      case "network":
        return error.code;
      default:
        return "unknown";
    }
  }
  // A fetch that never reached us.
  return error instanceof TypeError ? "network" : "unknown";
}

/**
 * A number as typed, in E.164 with the country's calling code: spaces, dashes, brackets and a leading 0 dropped; one
 * that starts with + is taken as whole. Null when it can't be a number.
 */
export function e164(typed: string, callingCode: string): string | null {
  const trimmed = typed.trim();
  const digits = trimmed.replace(/[\s().-]/g, "");
  const whole = digits.startsWith("+") ? digits : `+${callingCode}${digits.replace(/^0+/, "")}`;
  return /^\+[1-9]\d{6,14}$/.test(whole) ? whole : null;
}
