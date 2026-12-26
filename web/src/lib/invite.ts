/**
 * An invite code as people type it (ADR 0024): `IDLE-7K2Q-9XMD`, the prefix and two groups of four. It's shown in
 * groups as it's typed, in capitals, and a pasted code with spaces, lower case or no dashes comes out the same.
 * The server compares codes the same way (letters and digits only), so what's sent is only a convenience.
 */
const PREFIX = "IDLE";
const GROUP = 4;
const LENGTH = 2 * GROUP;

/** The 8 characters after the prefix, as far as they've been typed. */
function payload(raw: string): string {
  const letters = raw.toUpperCase().replace(/[^A-Z0-9]/g, "");
  return (letters.startsWith(PREFIX) ? letters.slice(PREFIX.length) : letters).slice(0, LENGTH);
}

/** What the field shows for what's been typed or pasted so far. */
export function formatInviteCode(raw: string): string {
  const letters = raw.toUpperCase().replace(/[^A-Z0-9]/g, "");
  // Still typing the prefix itself: "I", "ID", "IDL".
  if (letters.length > 0 && letters.length < PREFIX.length && PREFIX.startsWith(letters)) {
    return letters;
  }
  const rest = payload(raw);
  if (rest === "") {
    return letters === PREFIX ? `${PREFIX}-` : "";
  }
  return rest.length > GROUP ? `${PREFIX}-${rest.slice(0, GROUP)}-${rest.slice(GROUP)}` : `${PREFIX}-${rest}`;
}

/** Whether all 8 characters are there; the server says whether the code is one it accepts. */
export function isCompleteInviteCode(raw: string): boolean {
  return payload(raw).length === LENGTH;
}

const KEPT = "idleo.invite";
/** A code from a link is kept on this device a day at most: long enough to sign in and agree to the Terms. */
const KEPT_FOR_MS = 24 * 60 * 60_000;

/**
 * The code in an invite's link, `/join/#IDLE-7K2Q-9XMD` (ADR 0083), taken out of the address bar at once and kept on this
 * device until it's used. It's after the `#` so no server, log or preview ever has it. With no code in the address, the one
 * kept from before; null when there's none, or the link's is cut short.
 */
export function takeInviteFromLink(): string | null {
  // The page is drawn ahead of time by the build, where there's no address.
  if (typeof window === "undefined") {
    return null;
  }
  const { hash, pathname, search } = window.location;
  if (hash.length < 2) {
    return keptInvite();
  }
  window.history.replaceState(window.history.state, "", pathname + search);
  const code = formatInviteCode(hash.slice(1));
  if (!isCompleteInviteCode(code)) {
    return null;
  }
  try {
    localStorage.setItem(KEPT, JSON.stringify({ code, at: Date.now() }));
  } catch {
    // A blocked store: the code is asked for after sign-in, as without a link.
  }
  return code;
}

/** The code kept from an invite's link, or null: none, or a day has passed and it's dropped. */
export function keptInvite(): string | null {
  try {
    const kept = JSON.parse(localStorage.getItem(KEPT) ?? "null") as { code?: unknown; at?: unknown } | null;
    if (kept === null) {
      return null;
    }
    const age = Date.now() - Number(kept.at);
    if (typeof kept.code === "string" && isCompleteInviteCode(kept.code) && age >= 0 && age < KEPT_FOR_MS) {
      return kept.code;
    }
  } catch {
    // Blocked, or not what this app wrote: there's no code.
  }
  forgetInvite();
  return null;
}

export function forgetInvite(): void {
  try {
    localStorage.removeItem(KEPT);
  } catch {
    // A blocked store never kept one.
  }
}
