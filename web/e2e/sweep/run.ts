// The sweep (web/README.md "The sweep"): every page of every site in every state it can be in, everything on it pressed,
// and what it found, as text. It fails if it found anything.
//
//   node e2e/sweep/run.ts                              everything, into ../private/sweep/<date>/
//   node e2e/sweep/run.ts --grep "host /laptop" --project sweep-laptop --states full,empty
//   node e2e/sweep/run.ts --shard 2/6                  one part of it, as CI runs it
//   node e2e/sweep/run.ts --pseudo                     in the pseudo-languages instead, from dist-pseudo/ and its siblings
//   node e2e/sweep/run.ts --report-only --out <dir>    adds up what's already there
//
// It needs what the UI review does: the four sites built against the fixtures' API, and the development sign-in server.
import { spawnSync } from "node:child_process";
import { mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { serveSites, settings } from "../serve-sites.ts";

const web = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const { values: options } = parseArgs({
  options: {
    out: { type: "string" },
    project: { type: "string", default: "sweep-*" },
    states: { type: "string" },
    grep: { type: "string" },
    shard: { type: "string" },
    workers: { type: "string" },
    "look-only": { type: "boolean", default: false },
    pseudo: { type: "boolean", default: !!process.env.SWEEP_PSEUDO },
    "report-only": { type: "boolean", default: false },
  },
});
const today = new Date().toISOString().slice(0, 10);
const out = resolve(options.out ?? join(web, "..", "private", "sweep", today));

type Page = {
  site: string;
  path: string;
  state: string;
  project: string;
  pressed: number;
  problems: { kind: string; what: string; detail: string }[];
};

const lines = <T>(kind: string): T[] =>
  readdirSync(out)
    .filter((file) => file.startsWith(`${kind}-`) && file.endsWith(".jsonl"))
    .flatMap((file) => readFileSync(join(out, file), "utf8").trim().split("\n"))
    .filter((line) => line !== "")
    .map((line) => JSON.parse(line) as T);

/** The same problem on many pages is one problem: it's listed once, with where it shows. */
function report(): string {
  const pages = lines<Page>("page");
  const routes = new Set(pages.map((page) => `${page.site} ${page.path}`));
  const states = new Set(pages.map((page) => page.state));
  const found = new Map<string, { detail: string; at: Set<string> }>();
  for (const page of pages) {
    for (const { kind, what, detail } of page.problems) {
      const key = `${kind}: ${what}`;
      const known = found.get(key) ?? { detail, at: new Set<string>() };
      known.at.add(`${page.site} ${page.path} (${page.state}, ${page.project.replace("sweep-", "")})`);
      found.set(key, known);
    }
  }
  const elsewhere = [...new Set(lines<{ url: string }>("elsewhere").map(({ url }) => url))].sort();
  const rows = [...found].sort(([a], [b]) => a.localeCompare(b));
  return [
    `pages: ${routes.size} routes, ${states.size} states, ${pages.length} in all, ${pages.reduce((sum, page) => sum + page.pressed, 0)} controls pressed`,
    `problems: ${rows.length}`,
    ...rows.map(([what, { detail, at }]) => {
      const where = [...at];
      const more = where.length > 3 ? `, and ${where.length - 3} more` : "";
      return `- ${what}${detail ? ` [${detail}]` : ""}\n    ${where.slice(0, 3).join(", ")}${more}`;
    }),
    `links that leave our sites (${elsewhere.length}):`,
    ...elsewhere.map((url) => `  ${url}`),
    "",
  ].join("\n");
}

let status = 0;
if (!options["report-only"]) {
  rmSync(out, { recursive: true, force: true });
  mkdirSync(out, { recursive: true });
  const servers = await serveSites("sweep", options.pseudo ? "dist-pseudo" : "dist", true);
  const args = ["exec", "playwright", "test", `--project=${options.project}`, "--reporter=line"];
  for (const name of ["grep", "shard", "workers"] as const) {
    if (options[name]) {
      args.push(`--${name}=${options[name]}`);
    }
  }
  const run = spawnSync("pnpm", args, {
    cwd: web,
    stdio: ["ignore", "inherit", "inherit"],
    env: {
      ...process.env,
      ...settings,
      SWEEP_DIR: out,
      ...(options.pseudo ? { SWEEP_PSEUDO: "1" } : {}),
      ...(options.states ? { SWEEP_STATES: options.states } : {}),
      ...(options["look-only"] ? { SWEEP_LOOK_ONLY: "1" } : {}),
    },
  });
  status = run.status ?? 1;
  servers.forEach((server) => server.kill());
}
const text = report();
writeFileSync(join(out, "report.txt"), text);
console.log(text);
// The marketing pages' own tests record no pages.
if (text.startsWith("pages: 0 ") && !options.project.startsWith("sweep-landing")) {
  console.error("sweep: no page was opened, so this says nothing about any of them");
  process.exit(status || 1);
}
process.exit(status);
