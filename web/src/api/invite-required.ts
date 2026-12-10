import { navigate } from "wouter/use-browser-location";
import { ApiError } from "./errors";

/**
 * A waiting account (no invite code yet) is refused everything but its own account with 403 `invite-required`
 * (ADR 0024). Whichever request meets that, the person is taken to the invite step and brought back here after.
 * Checked on the one place every query and action passes, so no screen asks first and nothing is fetched early.
 * Returns whether it was that problem.
 */
export function sendToInviteStep(error: unknown): boolean {
  if (!(error instanceof ApiError) || error.type !== "/problems/invite-required") {
    return false;
  }
  const { pathname, search } = window.location;
  if (!pathname.startsWith("/invite/")) {
    const here = `${pathname}${search}`;
    navigate(here === "/" ? "/invite/" : `/invite/?next=${encodeURIComponent(here)}`, { replace: true });
  }
  return true;
}

/** The sign-in screen's words for each, by its `check`. */
const CHECKS: Record<string, string> = {
  "/problems/number-check-required": "email",
  "/problems/number-refused": "refused",
};

/**
 * A phone sign-in to an account the number hadn't signed in to for months (ADR 0068): the number may have a new owner,
 * so the account wants its email once; or support found it has one, and the number can't sign in to it. This sign-in is
 * ended, and the sign-in screen says which.
 */
export function sendToEmailSignIn(error: unknown, signOut: () => Promise<void>): boolean {
  const check = error instanceof ApiError && error.type ? CHECKS[error.type] : undefined;
  if (check === undefined) {
    return false;
  }
  void signOut().then(() => navigate(`/sign-in/?check=${check}`, { replace: true }));
  return true;
}
