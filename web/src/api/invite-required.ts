import { navigate } from "wouter/use-browser-location";
import { ApiError } from "./errors";

/** The step each refusal sends a person to: a waiting account to its invite code (ADR 0024), one without a name to choose it. */
const STEPS: Record<string, string> = {
  "/problems/invite-required": "/invite/",
  "/problems/username-required": "/username/",
};

/**
 * An account that hasn't finished setting up is refused everything but its own account: 403 `invite-required` until it
 * enters an invite code (ADR 0024), 403 `username-required` until it chooses a username (ADR 0077). Whichever request
 * meets one, the person is taken to that step and brought back here after. Checked on the one place every query and
 * action passes, so no screen asks first and nothing is fetched early. Returns the step, if it was one.
 */
export function sendToInviteStep(error: unknown): string | undefined {
  const step = error instanceof ApiError && error.type ? STEPS[error.type] : undefined;
  const { pathname, search } = window.location;
  if (step && !pathname.startsWith(step)) {
    const here = `${pathname}${search}`;
    navigate(here === "/" ? step : `${step}?next=${encodeURIComponent(here)}`, { replace: true });
  }
  return step;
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
