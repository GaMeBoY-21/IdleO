import type { Page } from "@playwright/test";
import { readdirSync, readFileSync } from "node:fs";
import { SCREENS as ADMIN_SCREENS } from "../src/sites/admin/screens";
import { SCREENS as APP_SCREENS } from "../src/sites/app/screens";
import { HOST_PATHS, laptopPath, laptopSessionsPath, pricePath } from "../src/sites/host/paths";
import { SCREENS as HOST_SCREENS } from "../src/sites/host/screens";
import { SHARED_SCREEN_MODULES } from "../src/sites/screen-modules";
import * as admin from "./fixtures-admin";
import { routes as adminApi } from "./fixtures-admin-routes";
import * as hosting from "./fixtures-hosting";
import { sessionThread } from "./fixtures";
import { RTX_3050, RTX_4060, RTX_4080 } from "./fixtures-gpus";
import { hostApi, renterApi, RUNNING, websiteApi } from "./fixtures-sites";
import * as support from "./fixtures-support";
import { ADMIN_URL, APP_URL, HOST_URL } from "./sites";
import { fakeApi, signIn, type Answer } from "./support";
import type { ReviewSite } from "./ui-review-capture";

/**
 * Every page of every site, from the sites' own screen lists and the website's build, and the states its data can be in:
 * what the UI review pictures (e2e/ui-review.spec.ts) and the sweep presses (e2e/sweep/).
 *
 * The states come from the sites' fixtures (e2e/fixtures-sites.ts, the console's routes()), changed in one place:
 * - full: as they are;
 * - loading: every request but the frame's held, never answered;
 * - error: every request but the frame's answered 503, so each screen's error state shows once its retries are spent;
 * - empty: every list in every answer emptied;
 * - few: every list cut to its first two;
 * - long: every name, title and description made long, with one long unbroken word, and every email long;
 * - many: every list in every answer made 60 long.
 */
export const SITE_URL = process.env.SITE_URL ?? "http://localhost:3002";
export type State = "full" | "loading" | "empty" | "few" | "error" | "long" | "many";

/** What the frame itself asks for, left as it is so a screen's own states are what shows. */
const FRAME =
  /^\/(v1\/me|v1\/public\/status|v1\/notifications|admin\/v1\/(session|table-settings.*|queue\/bulk\/lists|queue\/counts|approvals\/count|views))$/;
/** Fields that hold words a person reads, which `long` lengthens. */
const WORDY =
  /^(name|displayName|title|label|description|summary|reason|detail|note|body|subject|message|text|serviceName|templateName|gpuName|gpu|model|fileName|filename|hostName|company|city|address|legalName|tagline|what|why)$/;
/** Lists whose length is a chart's or a setting's, whoever's data it is. */
const FIXED = /^(weeks|days|hours|months|buckets|stars|topics)$/i;
const LONG = " with a much longer name than anyone expects, to see where it wraps or truncates";
const LONG_WORD = "Supercalifragilisticexpialidociousdatasetfolder";

function changed(value: unknown, state: State, key = "", depth = 0): unknown {
  if (Array.isArray(value)) {
    const objects = value.length > 0 && value.every((item) => item !== null && typeof item === "object");
    if (!objects) {
      return value;
    }
    // What a message can be about is the server's own settings, never empty.
    if (state === "empty" && key !== "topics") {
      return [];
    }
    // A chart's weeks and days are as many as it has, whoever's they are.
    if (state === "few" && depth < 3 && !FIXED.test(key)) {
      return value.slice(0, 2).map((item) => changed(item, state, key, depth + 1));
    }
    if (state === "many" && depth < 3 && !FIXED.test(key)) {
      return Array.from({ length: Math.max(60, value.length) }, (_, index) => {
        const item = value[index % value.length] as Record<string, unknown>;
        return index < value.length ? item : withId(item, index);
      });
    }
    return value.map((item) => changed(item, state, key, depth + 1));
  }
  if (value !== null && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value as Record<string, unknown>).map(([field, inner]) => [
        field,
        changed(inner, state, field, depth + 1),
      ]),
    );
  }
  if (state === "long" && typeof value === "string" && value.length > 0) {
    if (/^email$/i.test(key) && value.includes("@")) {
      return `a.much.longer.address.than.usual.${value.split("@")[0]}@an-unusually-long-domain-name.example.com`;
    }
    // Words, not a code the screen has words for.
    if (WORDY.test(key) && !/^[A-Z_]+$|^[a-z]+(_[a-z]+)+$/.test(value)) {
      return `${value} ${LONG_WORD}${LONG}`;
    }
  }
  return value;
}

/** A copy of a list's item with ids of its own, so a long list's rows are each its own. */
function withId(item: Record<string, unknown>, index: number): Record<string, unknown> {
  const suffix = index.toString(16).padStart(4, "0");
  return Object.fromEntries(
    Object.entries(item).map(([field, value]) => [
      field,
      /^(id|.*Id)$/.test(field) && typeof value === "string" && value.length > 4
        ? `${value.slice(0, -4)}${suffix}`
        : value,
    ]),
  );
}

/** The site's answers, changed for the state. */
export function inState(routes: Record<string, Answer>, state: State): Record<string, Answer> {
  return Object.fromEntries(
    Object.entries(routes).map(([path, answer]): [string, Answer] => {
      if (FRAME.test(path) || state === "full") {
        return [path, answer];
      }
      if (state === "loading") {
        return [path, "hold"];
      }
      if (state === "error") {
        return [path, { status: 503, problem: "unavailable" }];
      }
      if (typeof answer === "function") {
        return [
          path,
          (call, request) => {
            // A fixture that looks a record up by id doesn't know a long list's copies: those aren't there.
            let given: ReturnType<typeof answer>;
            try {
              given = answer(call, request);
            } catch {
              return { status: 404, problem: "not-found" };
            }
            return typeof given === "object" && "json" in given
              ? { ...given, json: changed(given.json, state) }
              : given;
          },
        ];
      }
      return [
        path,
        typeof answer === "object" && "json" in answer
          ? { ...answer, json: changed(answer.json, state) }
          : answer,
      ];
    }),
  );
}

export type Place = { site: ReviewSite; path: string; screen: string; signedOut?: boolean };

/** The console's screens, each as its sidebar names it, and a record's page as a screen of its own. */
const consoleLabels = new Map(
  [
    ...readFileSync(new URL("../src/features/admin/AdminConsole.tsx", import.meta.url), "utf8").matchAll(
      /\{ href: "(\/admin\/[^"]*)", label: "([^"]+)"/g,
    ),
  ].map((match) => [match[1]!, match[2]!]),
);
const SIGNED_OUT = new Set([
  "/join/",
  "/sign-in/",
  "/sign-in/finish/",
  "/account/delete/confirm/",
  "/account/delete/cancel/",
]);
/** Pages that need what only a link carries, opened from it, by site. */
const LINKED: Partial<Record<ReviewSite, Record<string, string>>> = {
  app: {
    "/session/": `/session/?id=${RUNNING.id}`,
    "/start/": `/start/?gpu=${RTX_4060.id}&service=fine-tune`,
    "/cli-login/": "/cli-login/?code=WDJB-MJHT",
    "/account/help/ticket/": `/account/help/ticket/?id=${support.PRIVACY_TICKET}`,
  },
  host: {
    [HOST_PATHS.laptop]: laptopPath(hosting.hostRunning.id),
    [HOST_PATHS.price]: pricePath(hosting.hostRunning.id),
    [HOST_PATHS.sessions]: laptopSessionsPath(hosting.hostRunning.id),
    [HOST_PATHS.link]: `/link/${hosting.LINK_ID}/`,
  },
};
const pagesOf = (site: ReviewSite, screens: Record<string, unknown>): Place[] =>
  Object.keys(screens)
    .filter((path) => !["/sign-in/finish/", "/agree/", "/invite/"].includes(path))
    .map((path) => ({
      site,
      path: LINKED[site]?.[path] ?? path,
      screen: path,
      signedOut: SIGNED_OUT.has(path),
    }));

export const PLACES: Place[] = [
  ...pagesOf("admin", ADMIN_SCREENS).map((place) => ({
    ...place,
    screen: consoleLabels.has(place.path) ? `${place.path} (${consoleLabels.get(place.path)})` : place.screen,
  })),
  ...[
    `/admin/users/?id=${admin.RENTER_ID}`,
    `/admin/hosts/?id=${admin.HOST_ID}`,
    `/admin/sessions/?id=${admin.SESSION_ID}`,
    `/admin/abuse/?id=${admin.ABUSE_OPEN_ID}`,
    `/admin/appeals/?id=${admin.appeal.id}`,
    `/admin/tickets/?id=${support.PRIVACY_TICKET}`,
    `/admin/bugs/?id=${support.BUG_ID}`,
    `/admin/payouts/?batch=${admin.BATCH_ID}`,
  ].map((path) => ({ site: "admin" as const, path, screen: `${path.split("?")[0]} a record` })),
  ...pagesOf("app", APP_SCREENS),
  { site: "app", path: `/browse/?id=${RTX_4080.id}`, screen: "/browse/ one GPU" },
  { site: "app", path: `/browse/?id=${RTX_3050.id}`, screen: "/browse/ one not measured" },
  {
    site: "app",
    path: `/browse/?view=compare&compare=${[RTX_4080, RTX_4060, RTX_3050].map((gpu) => gpu.id).join(",")}`,
    screen: "/browse/ compare",
  },
  { site: "app", path: "/browse/?view=table", screen: "/browse/ table" },
  { site: "app", path: `/start/?gpu=${RTX_4060.id}`, screen: "/start/ nothing chosen" },
  { site: "app", path: `/messages/?thread=${sessionThread().id}`, screen: "/messages/ open" },
  // The screens every site shares (Account and the rest) are the renter app's to picture; the host site's own are here.
  ...pagesOf("host", HOST_SCREENS).filter((place) => !(place.screen in SHARED_SCREEN_MODULES)),
  ...readdirSync(
    new URL(process.env.SWEEP_PSEUDO ? "../dist-pseudo-website" : "../dist-website", import.meta.url),
    { recursive: true },
  )
    .map(String)
    .filter((file) => file.endsWith("index.html"))
    .map((file) => `/${file.replace(/index\.html$/, "")}`)
    .filter((path) => !path.startsWith("/admin"))
    .sort()
    .map((path) => ({ site: "website" as const, path, screen: path, signedOut: true })),
];

export const ORIGIN: Record<ReviewSite, string> = {
  app: APP_URL,
  host: HOST_URL,
  admin: ADMIN_URL,
  website: SITE_URL,
};
export const API: Record<ReviewSite, () => Record<string, Answer>> = {
  app: renterApi,
  host: hostApi,
  admin: () => adminApi({ "/admin/v1/views": { json: { views: [] } } }),
  website: websiteApi,
};
/** How long each state takes to settle: the error state waits out the client's two retries. */
export const SETTLE: Record<State, number> = {
  full: 1200,
  loading: 700,
  empty: 1200,
  few: 1200,
  error: 4500,
  long: 1200,
  many: 1500,
};

export async function open(page: Page, place: Place, state: State): Promise<void> {
  await fakeApi(page, inState(API[place.site](), state));
  const origin = ORIGIN[place.site];
  if (place.signedOut) {
    await page.goto(`${origin}${place.path}`);
  } else {
    await signIn(page, "asha", place.path, origin);
  }
}
