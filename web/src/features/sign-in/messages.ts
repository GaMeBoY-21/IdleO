import { AuthError, type AuthErrorCode } from "@/auth";

/**
 * What went wrong signing in, and what to do next (web/DESIGN.md principle 4). Null: nothing to say. A phone code's and
 * linking's troubles have words of their own (phone-messages.ts, account/WaysIn.tsx), loaded only with them.
 */
const MESSAGES: Partial<Record<AuthErrorCode, string | null>> = {
  "popup-blocked":
    "Your browser blocked the Google sign-in window. Allow pop-ups for this site, or use your email instead.",
  "popup-closed": null,
  "link-expired": "This sign-in link has expired. Links work for an hour, so sign in again.",
  "link-used": "This sign-in link has already been used, or it's incomplete. Sign in again.",
  "not-a-link": "That isn't a sign-in link. Sign in again.",
  "wrong-email": "That isn't the address this link was sent to. Check it, or sign in again.",
  "invalid-email": "That doesn't look like an email address. Check it and try again.",
  // The same words for a wrong password and an email with no account (ADR 0084).
  "wrong-password": "That email and password don't match. Try again, or have a code emailed to you.",
  "weak-password": "That password is too short or too easy to guess. Choose another.",
  "too-many-tries": "That's too many tries for now. Have a code emailed to you instead.",
  network: "We couldn't reach the sign-in service. Check your connection and try again.",
  unknown: "Something went wrong signing you in. Try again, or use the other way to sign in.",
};

/** A code with no words here says what `unknown` says. */
export function signInMessage(error: unknown): string | null {
  const words = error instanceof AuthError ? MESSAGES[error.code] : undefined;
  return words === undefined ? MESSAGES.unknown! : words;
}
