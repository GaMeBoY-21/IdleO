import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * The four sites, built against the fixtures' API, served for the runs that need no stack: the UI review (ui-review.ts) and
 * the sweep (sweep/run.ts). The API's address is one nothing answers but the browser's own routes.
 */
const web = resolve(dirname(fileURLToPath(import.meta.url)), "..");

export const settings = {
  API_URL: process.env.API_URL ?? "http://localhost:8180",
  SIGN_IN_URL: process.env.SIGN_IN_URL ?? "http://localhost:8099/idleo-local",
  WEB_URL: process.env.WEB_URL ?? "http://localhost:3000",
  HOST_URL: process.env.HOST_URL ?? "http://localhost:3003",
  ADMIN_URL: process.env.ADMIN_URL ?? "http://localhost:3004",
  SITE_URL: process.env.SITE_URL ?? "http://localhost:3002",
};

async function answers(url: string): Promise<boolean> {
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(2000) });
    return response.status < 500;
  } catch {
    return false;
  }
}

/**
 * Serves each site from its build (`dist/` and its siblings, or another's); returns the servers started, to stop at the end. A
 * server holds the build it started with, so one that's already there may be an older build: `fresh` refuses it. Whatever was
 * started is stopped if the rest can't be.
 */
export async function serveSites(
  who: string,
  from = "dist",
  fresh = false,
): Promise<ReturnType<typeof spawn>[]> {
  if (!(await answers(`${settings.SIGN_IN_URL}/.well-known/openid-configuration`))) {
    console.error(
      `${who}: the development sign-in server isn't answering at ${settings.SIGN_IN_URL}: ` +
        "docker compose -p idleo-review -f control-plane/compose.yaml up -d sign-in",
    );
    process.exit(2);
  }
  const started: ReturnType<typeof spawn>[] = [];
  const giveUp = (why: string, status: number): never => {
    started.forEach((server) => server.kill());
    console.error(`${who}: ${why}`);
    process.exit(status);
  };
  for (const [dist, address, probe] of [
    [from, settings.WEB_URL, "/sign-in/"],
    [`${from}-host`, settings.HOST_URL, "/sign-in/"],
    [`${from}-admin`, settings.ADMIN_URL, "/sign-in/"],
    [`${from}-website`, settings.SITE_URL, "/"],
  ] as const) {
    if (await answers(`${address}${probe}`)) {
      if (fresh) {
        giveUp(`something already answers at ${address}: stop it, so what's checked is this build`, 2);
      }
      continue;
    }
    if (!existsSync(join(web, dist))) {
      giveUp(
        `nothing answers at ${address} and there's no ${dist}/ to serve: build first (web/README.md)`,
        2,
      );
    }
    const server = spawn(process.execPath, ["scripts/serve.ts"], {
      cwd: web,
      env: { ...process.env, IDLEO_DIST: dist, PORT: new URL(address).port },
      stdio: "ignore",
    });
    started.push(server);
    const deadline = Date.now() + 60_000;
    while (!(await answers(`${address}${probe}`))) {
      if (Date.now() > deadline) {
        giveUp(`${dist}/ didn't start at ${address}`, 1);
      }
      await new Promise((resolve) => setTimeout(resolve, 200));
    }
  }
  return started;
}
