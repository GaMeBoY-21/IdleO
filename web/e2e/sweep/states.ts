import * as data from "../fixtures";
import * as admin from "../fixtures-admin";
import * as credit from "../fixtures-credit";
import * as support from "../fixtures-support";
import { ADMIN_SHARED } from "../../src/sites/admin/screens";
import { SCREENS as HOST_SCREENS } from "../../src/sites/host/screens";
import { SHARED_SCREEN_MODULES } from "../../src/sites/screen-modules";
import { API, inState, PLACES, type Place, type State } from "../places";
import type { Answer } from "../support";

/**
 * The states the sweep sees every page in (e2e/places.ts's, and what can be wrong around a page rather than in its data):
 * - new: someone who signed in for the first time, with nothing agreed, nothing used and nothing listed;
 * - waiting: agreed, with no invite code yet;
 * - suspended: an account on hold;
 * - closed: an account in a country that isn't open;
 * - euro, yen, dinar: an account whose currency has two, no and three decimals, in its own time zone;
 * - expired: a sign-in that ran out, every request refused;
 * - slow: every answer a second and a half late;
 * - offline: no answer at all;
 * - pseudo, rtl: in the two pseudo-languages (scripts/pseudo-words.ts), from their own build.
 */
export type SweepState =
  | State
  | "new"
  | "waiting"
  | "suspended"
  | "closed"
  | "euro"
  | "yen"
  | "dinar"
  | "expired"
  | "slow"
  | "offline"
  | "pseudo"
  | "rtl";

export const DATA_STATES: State[] = ["full", "loading", "empty", "error", "long", "many"];

const abroad = {
  euro: { country: "DE", currency: "EUR", timeZone: "Europe/Berlin" },
  yen: { country: "JP", currency: "JPY", timeZone: "Asia/Tokyo" },
  dinar: { country: "BH", currency: "BHD", timeZone: "Asia/Bahrain" },
} as const;

/** The states a place can truly be in: a signed-out page has no account, and only the website's has any data. */
export function statesOf(place: Place): SweepState[] {
  if (process.env.SWEEP_PSEUDO) {
    if (place.site === "website") {
      return place.path.startsWith("/en-XA/") ? ["pseudo"] : place.path.startsWith("/ar-XB/") ? ["rtl"] : [];
    }
    return place.signedOut ? [] : ["pseudo", "rtl"];
  }
  if (place.site === "website") {
    return ["full", "loading", "empty", "error", "offline"];
  }
  if (place.signedOut) {
    return ["full", "offline"];
  }
  if (place.site === "admin") {
    return [...DATA_STATES, "expired", "offline"];
  }
  return [
    ...DATA_STATES,
    "new",
    "waiting",
    "suspended",
    "closed",
    "euro",
    "yen",
    "dinar",
    "expired",
    "slow",
    "offline",
  ];
}

/** Every amount in an answer said to be in the account's currency. */
function inCurrency(value: unknown, currency: string): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => inCurrency(item, currency));
  }
  if (value !== null && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([field, inner]) => [
        field,
        field === "currency" ? currency : inCurrency(inner, currency),
      ]),
    );
  }
  return value;
}

const markets: Answer = {
  json: {
    countries: ["IN", "DE", "JP", "BH", "US"].map((country) => ({
      country,
      currency: { IN: "INR", DE: "EUR", JP: "JPY", BH: "BHD", US: "USD" }[country]!,
      language: "en",
      renting: country === "IN",
      hosting: country === "IN",
    })),
  },
};

/** The console's records by any id: every list links to its own, and one of each is enough to open. */
const anyRecord: Record<string, Answer> = {
  "/admin/v1/control-room/stream": "hold",
  "/admin/v1/queue/macros": {
    json: {
      macros: [
        {
          id: "01a1a7bf-0000-7000-8000-00000000f002",
          type: "ticket",
          name: "Fixed",
          number: 1,
          body: "Hello, it's fixed.",
          version: 1,
        },
      ],
      nextCursor: null,
    },
  },
  "/admin/v1/notes/mentionable": { json: { admins: [{ id: admin.RENTER_ID, name: "Nikki" }] } },
  "/admin/v1/users/[^/]+": { json: admin.renter },
  "/admin/v1/hosts/[^/]+": { json: admin.host },
  "/admin/v1/hosts/[^/]+/self-test": { json: admin.hostSelfTest },
  "/admin/v1/sessions/[^/]+": { json: admin.session },
  "/admin/v1/sessions/[^/]+/evidence": { json: admin.sessionEvidence },
  "/admin/v1/tickets/[^/]+": { json: support.adminThread() },
  "/admin/v1/chargebacks/[^/]+": { json: admin.chargeback },
  "/admin/v1/tax/exports": { json: { exports: [], packs: [] } },
  "/admin/v1/ledger/transactions/[^/]+": { json: admin.ledgerTransaction },
  "/admin/v1/payouts/batches/[^/]+": { json: admin.adminPayouts.runs[1] },
};

const pictured = (region: object, me: object = data.me()): Answer => ({
  json: { ...me, region: { ...data.INDIA, ...region } },
  etag: '"3"',
});

/** The site's API in this state. */
export function apiIn(place: Place, state: SweepState): Record<string, Answer> {
  const reads: Record<string, Answer> = {
    "/v1/public/markets": markets,
    ...API[place.site](),
    ...(place.site === "admin" ? anyRecord : {}),
    // Credit that was bought, so asking for it back is there to press, and a top-up that's paid as soon as it's made.
    "/v1/wallet/refund-requests": { json: credit.refundRequests },
    "/v1/wallet/topups/[^/]+(/(check|confirm))?": { json: credit.topUp("paid") },
    "/v1/wallet/topups": { json: credit.topUp("pending") },
  };
  const empty = () => inState(reads, "empty");
  switch (state) {
    case "new":
      return { ...empty(), "/v1/me": { json: data.meNew(), etag: '"1"' } };
    case "waiting":
      return { ...empty(), "/v1/me": { json: data.meWaiting(), etag: '"1"' } };
    case "suspended":
      return { ...reads, "/v1/me": { json: data.meSuspended(), etag: '"1"' } };
    case "closed":
      return {
        ...empty(),
        "/v1/me": pictured(
          { ...abroad.euro, renting: false, hosting: false },
          { ...data.me(), unlocked: [] },
        ),
      };
    case "euro":
    case "yen":
    case "dinar": {
      const { currency } = abroad[state];
      return {
        ...Object.fromEntries(
          Object.entries(reads).map(([path, answer]): [string, Answer] => [
            path,
            typeof answer === "object" && "json" in answer
              ? { ...answer, json: inCurrency(answer.json, currency) }
              : answer,
          ]),
        ),
        "/v1/me": pictured(abroad[state]),
      };
    }
    case "expired":
      return Object.fromEntries(
        Object.keys(reads).map((path) => [path, { status: 401, problem: "unauthenticated" }]),
      );
    case "pseudo":
    case "rtl":
      return { ...reads, "/v1/me": pictured({ language: state === "rtl" ? "ar-XB" : "en-XA" }) };
    case "slow":
    case "offline":
      return reads;
    default:
      return inState(reads, state);
  }
}

const shared = (site: "app" | "host" | "admin", path: string): Place => ({ site, path, screen: path });

/**
 * Every page there is: the UI review's, the screens the host site shares with the renter app (its frame and its links are its
 * own), and agreeing to the Terms and an invite code, which only some accounts see.
 */
export const EVERY_PLACE: Place[] = [
  ...PLACES,
  ...Object.keys(HOST_SCREENS)
    .filter((path) => path in SHARED_SCREEN_MODULES && !ADMIN_SHARED.some((one) => one === path))
    .map((path) => ({
      ...shared("host", path === "/account/help/ticket/" ? `${path}?id=${support.PRIVACY_TICKET}` : path),
      signedOut: /^\/join\/|\/delete\/(confirm|cancel)\//.test(path),
    })),
  { ...shared("host", "/sign-in/"), signedOut: true },
];

/** Agreeing and the invite code: each opens for an account that still has it to do. */
export const FIRST_STEPS: { place: Place; state: SweepState }[] = (["app", "host"] as const).flatMap(
  (site) => [
    { place: shared(site, "/agree/"), state: "new" as const },
    { place: shared(site, "/invite/"), state: "waiting" as const },
  ],
);
