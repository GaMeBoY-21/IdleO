/**
 * The public pages' addresses (ADR 0029), in one place. The website has its own address, and the landing page is its
 * `/`; the app has another (`IDLEO_APP_URL`). A page of the website is a path on the website; everything that goes into
 * the app is built here from the app's address, so no page spells one out.
 */
export const LANDING = "/";
export const PRICING = "/pricing/";
/** The renter's own page (ADR 0058): how it works, the live prices, the sandbox, the questions, one way in. */
export const RENT = "/rent/";
export const GPUS = "/gpus/";
export const EARN = "/earn/";
export const DOCS = "/docs/";
export const FAQ = "/docs/faq/";
/** The FAQ's answer on who can look at a job, which says what the host could see. */
export const WHO_CAN_SEE_ANSWER = `${FAQ}#who-can-see-my-files-and-results`;
export const CLI = "/docs/cli/";
export const SDK = "/docs/sdk/";
/** The API reference's operations, and its schemas on a page of their own (the operations' page stays quick to load). */
export const API_OPERATIONS = "/docs/api/";
export const API_SCHEMAS = "/docs/api/schemas/";
export const TERMS = "/terms/";
export const PRIVACY = "/privacy/";
export const HOST_TERMS = "/host-terms/";
export const REFUNDS = "/refunds/";
export const CONTACT = "/contact/";
/** How to report a security problem, and what we do with a report (security.txt's Policy). */
export const SECURITY = "/security/";
/** The Windows app's releases and their hashes (ADR 0094), and the key that signs their lists. */
export const RELEASES = "/releases/";
export const RELEASE_KEY = `${RELEASES}release-key.pem`;
export const releasePath = (version: string): string => `${RELEASES}${version}/`;
/** The setup app's "Show me how" pages, one per laptop maker: `/help/virtualization/<maker>/`. */
export const HELP_VIRTUALIZATION = "/help/virtualization/";
/** Where the landing page used to be, before the website had its own address: it answers with a redirect to `/`. */
export const OLD_LANDING = "/about/";

/** The paths the app and the host site have for the buttons that leave the website. */
const APP_SIGN_IN = "/sign-in/";
const HOST_HOME = "/";

/** The addresses the website's buttons lead to, in the app. */
export interface EntryLinks {
  /** "Log in": the app's sign-in. */
  logIn: string;
  /** "Get started": the same, which says "Create your account" because of `start=1`. */
  getStarted: string;
  /** "Start hosting": the host site's home (ADR 0058), through its sign-in if the person isn't. */
  startHosting: string;
}

/**
 * The links from the renter app's address (`IDLEO_APP_URL`) and the host site's (`IDLEO_HOST_URL`), with or without a
 * trailing slash.
 */
export function entryLinks(appUrl: string, hostUrl: string): EntryLinks {
  const app = appUrl.replace(/\/+$/, "");
  const host = hostUrl.replace(/\/+$/, "");
  return {
    logIn: `${app}${APP_SIGN_IN}`,
    getStarted: `${app}${APP_SIGN_IN}?start=1`,
    startHosting: `${host}${HOST_HOME}`,
  };
}
