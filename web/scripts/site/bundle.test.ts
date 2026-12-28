// @vitest-environment node
import { spawnSync } from "node:child_process";
import { mkdtempSync, readdirSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

/**
 * The app's code is never loaded on a public page (ADR 0029): the public site is its own build, so its scripts hold only
 * what src/site/ imports, and the sources may import only the few plain modules the app shares with it.
 */
const web = fileURLToPath(new URL("../../", import.meta.url));
const out = mkdtempSync(join(tmpdir(), "idleo-site-"));
const build = spawnSync(
  join(web, "node_modules/.bin/vite"),
  ["build", "--config", "vite.site.config.ts", "--outDir", out, "--logLevel", "error"],
  { cwd: web, encoding: "utf8" },
);

const files = (directory: string): string[] =>
  readdirSync(directory, { withFileTypes: true }).flatMap((entry) =>
    entry.isDirectory() ? files(join(directory, entry.name)) : [join(directory, entry.name)],
  );

/** What a script of the public site may import from the app: money, the host's share, the class names, the brand. */
const SHARED = [
  "@/lib/money",
  "@/lib/region",
  // The reader's language (ADR 0066): nothing at all while there's only English.
  "virtual:words",
  // A country's name and the one a browser looks like it's in (ADR 0066).
  "@/lib/countries",
  "@/lib/hosting",
  // Words both say: what a laptop needs to host, and who could look at a job.
  "@/lib/host-needs",
  "@/lib/who-can-see",
  "@/lib/cn",
  // A GPU's name as people say it, on the GPUs page's measured speeds (ADR 0087).
  "@/lib/gpu",
  "@/brand/brand",
  "@/brand/Wordmark",
  // The footer's Appearance switch, which shares its cookie with the app.
  "@/design/theme",
  // What real visits meet, reported by every page after it has loaded (ADR 0036).
  "@/telemetry/early-errors",
  "@/telemetry/report",
  "@/telemetry/privacy",
  // The limits on a message to support, the same as the app's form (ADR 0037).
  "@/lib/support",
];

/** Data the site may read from outside its folder: the GPU memory classes, the one copy every client reads (ADR 0085). */
const DATA = [join(web, "../api/gpu-classes.json")];

describe("the public site's bundle", () => {
  it("builds", () => {
    expect(build.status, build.stderr).toBe(0);
  });

  it("holds none of the app: no React, query cache, router, sign-in, or any call but the public availability, the Windows app's release and the vitals", () => {
    const scripts = files(out).filter((file) => file.endsWith(".js"));
    expect(scripts.length).toBeGreaterThanOrEqual(3);
    for (const script of scripts) {
      const code = readFileSync(script, "utf8");
      for (const marker of [
        "react",
        "useState",
        "QueryClient",
        "wouter",
        "firebase",
        "oidc",
        "idb-keyval",
        "openapi-fetch",
        "Authorization",
        "/admin/",
      ]) {
        expect(code, `${relative(out, script)} has ${marker}`).not.toContain(marker);
      }
      for (const call of code.matchAll(/\/v1\/[\w/-]*/g)) {
        expect(
          [
            "/v1/public/availability",
            // Which countries are open, and who to tell when another is (ADR 0066).
            "/v1/public/markets",
            "/v1/public/country-waitlist",
            "/v1/agent-releases/latest",
            "/v1/vitals",
            // Contact and Privacy (ADR 0037): the grievance officer and the topics, and the Contact form's message.
            "/v1/public/contact",
            "/v1/support/tickets",
            // The footer's status line on every page (ADR 0056).
            "/v1/public/status",
          ],
          relative(out, script),
        ).toContain(call[0]);
      }
    }
  });

  it("is small: every script and the style sheet together are a few kilobytes", () => {
    const total = files(out)
      .filter((file) => /\.(js|css)$/.test(file))
      .reduce((sum, file) => sum + readFileSync(file).length, 0);
    expect(total).toBeLessThan(60_000);
  });

  it("is written only from what src/site/ imports, and the plain modules it shares", () => {
    const sources = files(join(web, "src/site")).filter(
      (file) => /\.(ts|tsx|css)$/.test(file) && !/\.test\./.test(file),
    );
    for (const source of sources) {
      const code = readFileSync(source, "utf8");
      for (const imported of code.matchAll(/(?:from|import)\s+["']([^"']+)["']/g)) {
        const target = imported[1]!;
        const allowed =
          target.startsWith(".") ||
          target.startsWith("react-dom/server") ||
          target === "react" ||
          SHARED.includes(target) ||
          // the type of the shared money helper's own dependencies
          target === "tailwindcss" ||
          // two of the three parts "tailwindcss" is, which the style sheet takes without the third, the preflight
          target === "tailwindcss/theme.css" ||
          target === "tailwindcss/utilities.css";
        expect(allowed, `${relative(web, source)} imports ${target}`).toBe(true);
      }
      // A relative import must stay inside the site's own folder.
      for (const imported of code.matchAll(/from\s+["'](\.[^"']*)["']/g)) {
        const resolved = join(dirname(source), imported[1]!);
        expect(
          resolved.startsWith(join(web, "src/site")) ||
            resolved.startsWith(join(web, "src/brand")) ||
            DATA.includes(resolved),
          `${source} imports ${imported[1]}`,
        ).toBe(true);
      }
    }
  });
});
