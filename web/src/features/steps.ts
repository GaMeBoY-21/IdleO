/**
 * The addresses of the steps of setting an account up, for the frame every screen loads (src/sites/frame.tsx) and for what
 * decides which step is next (./after-sign-in).
 */

/** A step of setting the account up (`/agree/`, `/username/`), coming back to `next` after. */
export function step(at: string, next: string | null): string {
  const to = safeNext(next);
  return to === "/" ? at : `${at}?next=${encodeURIComponent(to)}`;
}

/** The Terms and privacy step, coming back to `next` after. */
export const agreeStep = (next: string | null) => step("/agree/", next);

/** Only a path in this app, never another site: a browser reads a backslash after the first slash as a second slash. */
export function safeNext(next: string | null): string {
  return next && next.startsWith("/") && next[1] !== "/" && next[1] !== "\\" ? next : "/";
}
