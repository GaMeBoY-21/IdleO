/**
 * The admin site's one Trusted Types policy (security/headers.ts turns it on). Its header refuses
 * every place the DOM makes code or markup out of a plain string, and the browser asks this policy instead: a script's
 * address passes if it is ours, or Google's sign-in, which Firebase loads; markup never does. So a string that reaches the page
 * from a person's name or message can't become code there, whatever component it got through. Google's script makes its own
 * markup under two names the header lists (headers.ts).
 */
const ALLOWED = [window.location.origin, "https://apis.google.com"];

interface TrustedTypes {
  createPolicy(name: string, rules: { createScriptURL(url: string): string | null }): unknown;
}

/** The script's address if it may load, else null, which the browser refuses. */
export function scriptAddress(url: string, allowed: readonly string[] = ALLOWED): string | null {
  const parsed = new URL(url, window.location.href);
  // A blob: address has the origin of the page that made it, so the origin alone would let one through.
  return /^https?:$/.test(parsed.protocol) && allowed.includes(parsed.origin) ? url : null;
}

/** Before anything else runs. A browser without Trusted Types ignores the header too. */
export function trustOnlyOurScripts(): void {
  (window as unknown as { trustedTypes?: TrustedTypes }).trustedTypes?.createPolicy("default", {
    createScriptURL: (url) => scriptAddress(url),
  });
}
