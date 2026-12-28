/** What the machine page tells its owner of what jobs use and reach. Apart from hosting.ts, which the host site's home loads. */

/**
 * What the machine page tells its owner about their internet (ADR 0038): the most a job may upload at once, half of what
 * the host app measured the line to be, never under its floor ("Jobs use at most 25 Mbit/s of your upload"); before the
 * first speed check it says so, as the host app uses its floor until then.
 */
export function uploadLine(uploadCapKbps: number | null | undefined): string {
  if (!uploadCapKbps) {
    return "Jobs use a little of your upload until the app checks your line.";
  }
  const mbit = uploadCapKbps / 1_000;
  return `Jobs use at most ${Number.isInteger(mbit) ? mbit : mbit.toFixed(1)} Mbit/s of your upload.`;
}

/** What the machine page says jobs reach on the internet (ADR 0081): never which sites a renter added. */
export const INTERNET_LINE =
  "Jobs reach only package and model sites, like PyPI and Hugging Face, or no internet, as each renter chooses.";

/** A session's line on what it could reach: "Internet: limited to package sites", or "Internet: none". */
export function sessionInternetLine(internet: "package-sites" | "none"): string {
  return internet === "none" ? "Internet: none" : "Internet: limited to package sites";
}

/** What the machine page says of the owner's other Linux apps, which share Windows' Linux layer with renters' jobs (ADR 0081). */
export function otherLinuxLine(apps: number): string {
  return apps === 1
    ? "1 other Linux app shares Windows' Linux layer with IdleO. Keep no personal files in it."
    : `${apps} other Linux apps share Windows' Linux layer with IdleO. Keep no personal files in them.`;
}

/** What an owner does when WSL is on mirrored networking, which the sandbox wasn't built for: the host app's own words. */
export const MIRRORED_FIX =
  "WSL is set to mirrored networking, which IdleO's Linux space wasn't built for. Remove networkingMode=mirrored from .wslconfig in your user folder, restart, and we'll carry on by ourselves.";
