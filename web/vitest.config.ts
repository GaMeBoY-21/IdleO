import react from "@vitejs/plugin-react";
import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";
import { words } from "./scripts/words-plugin.ts";

const src = (path = "") => fileURLToPath(new URL(path ? `./src/${path}` : "./src", import.meta.url));

/**
 * `@site` is the site a build is for (vite.config.ts, ADR 0058). The tests run as the renter app's, as its build does;
 * the host project runs again the tests that draw a whole site (its pre-rendered frames, its bars) with the host site's,
 * and the admin project its pre-rendered frames (it has no bars of the sites': the console draws its own).
 */
const SITE_TESTS = ["src/test/prerender.test.tsx", "src/test/site-frame.test.tsx"];

// A browser in India, as the browser suites' is (playwright.config.ts): a runner in UTC tests the same times.
process.env.TZ = "Asia/Kolkata";

export default defineConfig({
  plugins: [words({ found: [] }), react()],
  // No .env file: the tests see only the settings below, never a machine's own (web/.env.local's real sign-in made a
  // credit test start the real sign-in, which jsdom can't hold, on the one machine that has it).
  envDir: false,
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./src/test/setup.ts"],
    env: { VITE_AUTH: "oidc-mock", IDLEO_DOMAIN: "idleo.in" },
    testTimeout: 30_000,
    css: false,
    projects: [
      {
        extends: true,
        resolve: { alias: { "@site": src("sites/app"), "@": src() } },
        test: { name: "app", include: ["src/**/*.test.{ts,tsx}", "scripts/**/*.test.ts"] },
      },
      {
        extends: true,
        resolve: { alias: { "@site": src("sites/host"), "@": src() } },
        test: { name: "host", include: SITE_TESTS, env: { IDLEO_WEB_SITE: "host" } },
      },
      {
        extends: true,
        resolve: { alias: { "@site": src("sites/admin"), "@": src() } },
        test: { name: "admin", include: ["src/test/prerender.test.tsx"], env: { IDLEO_WEB_SITE: "admin" } },
      },
    ],
  },
});
