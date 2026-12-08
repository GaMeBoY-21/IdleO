// Builds the four sites as the sweep and the UI review open them: against the fixtures' API, which only the browser's own
// routes answer, signing in with the development sign-in server, at the addresses e2e/serve-sites.ts serves them at.
//
//   node e2e/sweep/build.ts             into dist/, dist-host/, dist-admin/ and dist-website/
//   node e2e/sweep/build.ts --pseudo    in the two pseudo-languages (scripts/pseudo-words.ts), into dist-pseudo/ and its siblings
import { spawnSync } from "node:child_process";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { settings } from "../serve-sites.ts";

const web = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const pseudo = process.argv.includes("--pseudo") || !!process.env.SWEEP_PSEUDO;
const words = "dist-pseudo-words";
const env = {
  ...process.env,
  IDLEO_DEPLOYMENT: "local",
  IDLEO_SITE_URL: settings.SITE_URL,
  IDLEO_APP_URL: settings.WEB_URL,
  IDLEO_HOST_URL: settings.HOST_URL,
  IDLEO_ADMIN_URL: settings.ADMIN_URL,
  VITE_API_URL: settings.API_URL,
  VITE_STORAGE_URL: `http://localhost:${process.env.LOCAL_STORAGE_PORT ?? "9100"}`,
  VITE_AUTH: "oidc-mock",
  VITE_OIDC_ISSUER: settings.SIGN_IN_URL,
  VITE_OIDC_CLIENT_ID: "idleo-local",
  VITE_CHECKOUT_URL: `${settings.WEB_URL}/checkout.js`,
  ...(pseudo
    ? { IDLEO_LOCALES: words, IDLEO_DIST: "dist-pseudo", IDLEO_WEBSITE_DIST: "dist-pseudo-website" }
    : {}),
};

function run(command: string, ...args: string[]): void {
  const done = spawnSync(command, args, { cwd: web, env, stdio: ["ignore", "inherit", "inherit"] });
  if (done.status !== 0) {
    process.exit(done.status ?? 1);
  }
}

if (pseudo) {
  run(process.execPath, "scripts/pseudo-words.ts", words);
}
run("pnpm", "build");
run("pnpm", "build:site");
