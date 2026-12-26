/**
 * What a build may be configured with (ADR 0018). Checked when vite.config.ts loads, so a wrong combination
 * never produces a bundle. Above all, only a local build may use the OIDC mock sign-in adapter: the mock
 * server signs in anyone as anyone.
 */

export type Deployment = "local" | "staging" | "production";
export type AuthAdapterName = "firebase" | "oidc-mock";

export interface BuildEnv {
  IDLEO_DEPLOYMENT?: string | undefined;
  VITE_AUTH?: string | undefined;
  VITE_API_URL?: string | undefined;
  /** Object storage, which the browser uploads inputs to straight from the page (ADR 0019). */
  VITE_STORAGE_URL?: string | undefined;
  /**
   * Razorpay's Checkout script (ADR 0039): a deployed build must name Razorpay's own; a local one may name the fake
   * Razorpay's, or leave it out (no payments).
   */
  VITE_CHECKOUT_URL?: string | undefined;
  /**
   * The Credit page's policy for Checkout's origins: `enforce` (the default), or `report-only` while collecting them in
   * a real test-mode check, which staging may build and production never.
   */
  IDLEO_CHECKOUT_CSP?: string | undefined;
  /** Where the add-a-machine screen sends owners for the install steps; the repository's runbook if left out. */
  VITE_HOST_RUNBOOK_URL?: string | undefined;
  /** The public site's own address, for its sitemap and canonical links (ADR 0029); a local build may leave it out. */
  IDLEO_SITE_URL?: string | undefined;
  /** The app's own address, where the website's "Log in" and "Get started" lead (ADR 0029); a local build may leave it out. */
  IDLEO_APP_URL?: string | undefined;
  /** The host site's address (ADR 0058), where "Start hosting" and the renter app's old hosting addresses lead. */
  IDLEO_HOST_URL?: string | undefined;
  /** The admin site's address (ADR 0058), where the renter app's old console addresses lead. */
  IDLEO_ADMIN_URL?: string | undefined;
  VITE_OIDC_ISSUER?: string | undefined;
  VITE_OIDC_CLIENT_ID?: string | undefined;
  VITE_FIREBASE_API_KEY?: string | undefined;
  VITE_FIREBASE_AUTH_DOMAIN?: string | undefined;
  VITE_FIREBASE_PROJECT_ID?: string | undefined;
  /**
   * Whether a phone code signs in, and can be added as a way in (ADR 0068): `on` (the default), or `off` where nobody has
   * set up texting codes, as production's invite-only pilot hasn't (ADR 0070).
   */
  IDLEO_PHONE_SIGN_IN?: string | undefined;
  /**
   * Whether a password signs in, and can be chosen (ADR 0084): `on` (the default), or `off` until the sign-in provider is set
   * up for passwords. The admin site never has them.
   */
  IDLEO_PASSWORD_SIGN_IN?: string | undefined;
}

const LOCAL_HOSTS = ["localhost", "127.0.0.1", "[::1]"];

/** The one Checkout script a deployed build may load (https://razorpay.com/docs/payments/payment-gateway/web-integration/standard/). */
export const RAZORPAY_CHECKOUT_URL = "https://checkout.razorpay.com/v1/checkout.js";

function isLocalOrPlain(url: string): boolean {
  try {
    const parsed = new URL(url);
    return parsed.protocol !== "https:" || LOCAL_HOSTS.includes(parsed.hostname);
  } catch {
    return true;
  }
}

/** The addresses every build links between (ADR 0029, ADR 0058), each with its setting and the local stack's. */
const ADDRESSES = [
  { setting: "IDLEO_SITE_URL", what: "the public site", short: "site", local: "http://localhost:3002" },
  { setting: "IDLEO_APP_URL", what: "the app", short: "app", local: "http://localhost:3000" },
  { setting: "IDLEO_HOST_URL", what: "the host site", short: "host site", local: "http://localhost:3003" },
  { setting: "IDLEO_ADMIN_URL", what: "the admin site", short: "admin site", local: "http://localhost:3004" },
] as const;

/**
 * The addresses a deployed build needs (ADR 0029, ADR 0058): the website's, `IDLEO_SITE_URL`, the renter app's,
 * `IDLEO_APP_URL`, the host site's, `IDLEO_HOST_URL`, and the admin site's, `IDLEO_ADMIN_URL`, each https and not on this
 * machine. A local build may leave them out. Every build checks all four, since the sites link and redirect to each
 * other.
 */
export function siteSettingsProblems(env: BuildEnv): string[] {
  const problems: string[] = [];
  const deployment = env.IDLEO_DEPLOYMENT ?? "local";
  if (deployment === "local") {
    return problems;
  }
  for (const { setting, what, short } of ADDRESSES) {
    const value = env[setting];
    if (!value) {
      problems.push(`a ${deployment} build needs ${setting}, ${what}'s address`);
    } else if (isLocalOrPlain(value)) {
      problems.push(`a ${deployment} build needs an https ${short} address that isn't on this machine`);
    }
  }
  return problems;
}

/** The four addresses, without a trailing slash: the settings', or the local stack's. Refuses a deployed build without them. */
export function assertSiteAddresses(env: BuildEnv): {
  site: string;
  app: string;
  host: string;
  admin: string;
} {
  const problems = siteSettingsProblems(env);
  if (problems.length > 0) {
    throw new Error(`Refusing to build: ${problems.join("; ")}`);
  }
  const [site, app, host, admin] = ADDRESSES.map(({ setting, local }) =>
    (env[setting] ?? local).replace(/\/+$/, ""),
  );
  return { site: site!, app: app!, host: host!, admin: admin! };
}

/** Every problem with these settings; empty when the build may go ahead. */
export function buildSettingsProblems(env: BuildEnv): string[] {
  const problems: string[] = [];
  const deployment = env.IDLEO_DEPLOYMENT ?? "local";
  if (!["local", "staging", "production"].includes(deployment)) {
    problems.push(`IDLEO_DEPLOYMENT must be local, staging or production, not ${deployment}`);
  }
  const auth = env.VITE_AUTH ?? "";
  if (!["firebase", "oidc-mock"].includes(auth)) {
    problems.push("VITE_AUTH must be firebase or oidc-mock");
  }
  if (auth === "oidc-mock" && deployment !== "local") {
    problems.push(`a ${deployment} build can't use the oidc-mock sign-in adapter; use firebase`);
  }
  if (!env.VITE_API_URL) {
    problems.push("VITE_API_URL is missing");
  } else if (deployment !== "local" && isLocalOrPlain(env.VITE_API_URL)) {
    problems.push(`a ${deployment} build needs an https API that isn't on this machine`);
  }
  if (!env.VITE_STORAGE_URL) {
    problems.push("VITE_STORAGE_URL is missing");
  } else if (deployment !== "local" && isLocalOrPlain(env.VITE_STORAGE_URL)) {
    problems.push(`a ${deployment} build needs https storage that isn't on this machine`);
  }
  if (deployment !== "local" && env.VITE_CHECKOUT_URL !== RAZORPAY_CHECKOUT_URL) {
    problems.push(
      `a ${deployment} build needs VITE_CHECKOUT_URL=${RAZORPAY_CHECKOUT_URL}, Razorpay's own Checkout`,
    );
  }
  const checkoutPolicy = env.IDLEO_CHECKOUT_CSP ?? "enforce";
  if (!["enforce", "report-only"].includes(checkoutPolicy)) {
    problems.push(`IDLEO_CHECKOUT_CSP must be enforce or report-only, not ${checkoutPolicy}`);
  } else if (checkoutPolicy === "report-only" && deployment === "production") {
    problems.push(
      "a production build enforces the Credit page's policy; IDLEO_CHECKOUT_CSP=report-only is for staging",
    );
  }
  if (!["on", "off"].includes(env.IDLEO_PHONE_SIGN_IN ?? "on")) {
    problems.push(`IDLEO_PHONE_SIGN_IN must be on or off, not ${env.IDLEO_PHONE_SIGN_IN}`);
  }
  if (!["on", "off"].includes(env.IDLEO_PASSWORD_SIGN_IN ?? "on")) {
    problems.push(`IDLEO_PASSWORD_SIGN_IN must be on or off, not ${env.IDLEO_PASSWORD_SIGN_IN}`);
  }
  problems.push(...siteSettingsProblems(env));
  if (auth === "oidc-mock" && (!env.VITE_OIDC_ISSUER || !env.VITE_OIDC_CLIENT_ID)) {
    problems.push("the oidc-mock adapter needs VITE_OIDC_ISSUER and VITE_OIDC_CLIENT_ID");
  }
  if (
    auth === "firebase" &&
    (!env.VITE_FIREBASE_API_KEY || !env.VITE_FIREBASE_AUTH_DOMAIN || !env.VITE_FIREBASE_PROJECT_ID)
  ) {
    problems.push(
      "the firebase adapter needs VITE_FIREBASE_API_KEY, VITE_FIREBASE_AUTH_DOMAIN and VITE_FIREBASE_PROJECT_ID",
    );
  }
  return problems;
}

export function assertBuildSettings(env: BuildEnv): void {
  const problems = buildSettingsProblems(env);
  if (problems.length > 0) {
    throw new Error(`Refusing to build the web app: ${problems.join("; ")}`);
  }
}
