// The website's own output (ADR 0029): writes the public pages into dist-website/, apart from the app's dist/. They are
// plain HTML drawn at build time by src/site/render.tsx (built apart from the app, vite.site.config.ts), linking the
// style sheet and, on the two pages with something live, one small script. Nothing of the app is on them. Also writes
// the 404 page, sitemap.xml, robots.txt, the headers a host should send, and the redirect from the old landing page. The
// home page's planet is a build of its own (vite.motion.config.ts): its files are copied under /site-assets/motion/
// and its entry is named on the pages that load it, for src/site/islands/motion.ts to fetch after the page has painted.
import { createHash } from "node:crypto";
import { cpSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { assertSiteAddresses } from "../src/build-settings.ts";
import { brand } from "../src/brand/brand.ts";
import { themeBootScript } from "../src/design/theme.ts";
import { contentSecurityPolicy, securityHeaders } from "../src/security/headers.ts";
import { securityTxt } from "../src/security/security-txt.ts";
import { securityContact } from "./domain.ts";
import type { PageDef, SiteContext } from "../src/site/context.ts";
import {
  OLD_LANDING,
  LANDING,
  RELEASE_KEY,
  releasePath,
  SECURITY,
  type EntryLinks,
} from "../src/site/paths.ts";
import { writePagesConfig } from "./pages-config.ts";
import { siteContext } from "./site/context.ts";
import { languages, wordsOf } from "./words-plugin.ts";

const here = (path: string) => fileURLToPath(new URL(`../${path}`, import.meta.url));
const dist = here(`${process.env.IDLEO_WEBSITE_DIST ?? "dist-website"}/`);
const siteDist = here(`${process.env.IDLEO_SITE_DIST ?? "dist-site"}/`);
const motionDist = here(`${process.env.IDLEO_SITE_DIST ?? "dist-site"}-motion/`);

type Chunk = { file: string; css?: string[]; imports?: string[]; isEntry?: boolean };
const manifest = JSON.parse(readFileSync(`${siteDist}.vite/manifest.json`, "utf8")) as Record<string, Chunk>;

const env = process.env;
// A deployed build needs every site's address; a local one has the local stack's (start.sh): the website at :3002, the
// renter app at :3000, the host site at :3003.
const { site: siteUrl, app: appUrl, host: hostUrl } = assertSiteAddresses(env);
const motionManifest = JSON.parse(readFileSync(`${motionDist}.vite/manifest.json`, "utf8")) as Record<
  string,
  Chunk
>;
const motionEntry = motionManifest["src/motion/index.ts"]?.file;
if (!motionEntry) {
  throw new Error("no src/motion/index.ts in the motion build's manifest (vite.motion.config.ts)");
}
const stylesheet = manifest["src/site/site.css"]?.file;
if (!stylesheet) {
  throw new Error("no style sheet for the public pages in the site build's manifest");
}

/** A script entry and the chunks it imports statically, for the page to load and preload. */
function script(source: string): { entry: string; preload: string[] } {
  const chunk = manifest[source];
  if (!chunk) {
    throw new Error(`no ${source} in the site build's manifest`);
  }
  const preload: string[] = [];
  const walk = (key: string) => {
    for (const imported of manifest[key]?.imports ?? []) {
      if (!preload.includes(manifest[imported]!.file)) {
        preload.push(manifest[imported]!.file);
        walk(imported);
      }
    }
  };
  walk(source);
  return { entry: chunk.file, preload };
}

const ISLANDS = {
  pricing: "src/site/islands/pricing.ts",
  gpus: "src/site/islands/gpus.ts",
  landing: "src/site/islands/landing.ts",
  motion: "src/site/islands/motion.ts",
  earn: "src/site/islands/earn.ts",
  contact: "src/site/islands/contact.ts",
  grievance: "src/site/islands/grievance.ts",
  reading: "src/site/islands/reading.ts",
  schemaLinks: "src/site/islands/schemaLinks.ts",
  vitals: "src/site/islands/vitals.ts",
  theme: "src/site/islands/theme.ts",
} as const;
// The reporter, which vitals.ts adds once the page has loaded (ADR 0036): named on every page, fetched by none at first.
const reportEntry = script("src/site/islands/report.ts").entry;

const sha = (body: string) => `sha256-${createHash("sha256").update(body, "utf8").digest("base64")}`;
// The one inline script is the theme's (src/design/theme.ts), which the app's pages carry too, so a chosen theme never
// flashes the other first. The pages allow its hash and nothing else; they talk to the API only for the live prices.
const themeBoot = themeBootScript;
const csp = contentSecurityPolicy(
  { ...env, VITE_AUTH: undefined, VITE_STORAGE_URL: undefined, VITE_OIDC_ISSUER: undefined },
  [sha(themeBoot)],
);
const escape = (text: string) => text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;");

/**
 * The rendered body with the line breaks between block and table tags taken out: they are never drawn, and the API reference
 * is a quarter of a megabyte of them, which a first load on a slow phone pays for (the pages' speed budget). Whitespace
 * between inline tags is kept, since it is drawn.
 */
const tighten = (html: string) =>
  html.replace(
    /(<\/(?:tr|td|th|thead|tbody|table|div|p|ul|ol|li|h[1-6]|section)>|<(?:tr|thead|tbody|table)(?:\s[^>]*)?>)\n(?=<)/g,
    "$1",
  );

/** Every language the website is in: English at each page's own address, another under its own folder, `/de/rent/`. */
const spoken = ["en", ...languages()];
const folder = (language: string) => (language === "en" ? "" : `/${language}`);

function document(page: PageDef, body: string, language = "en", say = (text: string) => text): string {
  // The title whole when it's a sentence of its own, else part by part ("Terms · IdleO" is "{0} · {1}", with no words).
  const titleIn = (title: string): string => {
    const whole = say(title);
    return whole !== title
      ? whole
      : title
          .split(" · ")
          .map((part) => say(part))
          .join(" · ");
  };
  const url = `${siteUrl}${folder(language)}${page.path}`;
  const others =
    spoken.length > 1
      ? spoken
          .map(
            (one) =>
              `    <link rel="alternate" hreflang="${one}" href="${siteUrl}${folder(one)}${page.path}" />\n`,
          )
          .join("")
      : "";
  // For the page's few scripts: data, which the policy lets nobody run.
  const table =
    language === "en"
      ? ""
      : `<script type="application/json" id="words">${JSON.stringify(wordsOf(language)).replace(/</g, "\\u003c")}</script>\n`;
  // Every page reports what real visits meet (ADR 0036), after it has loaded; Pricing and Earn have their own script too, and every page the Appearance switch's.
  const loaded = [...page.islands, "vitals" as const, "theme" as const].map((island) =>
    script(ISLANDS[island]),
  );
  const preloads = [...new Set(loaded.flatMap((one) => one.preload))];
  return `<!doctype html>
<html lang="${language === "en" ? "en-IN" : language}"${/^(ar|fa|he|ur)\b/.test(language) ? ' dir="rtl"' : ""}>
  <head>
    <meta charset="utf-8" />
    <meta http-equiv="Content-Security-Policy" content="${csp}" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <meta name="referrer" content="strict-origin-when-cross-origin" />
    <title>${escape(titleIn(page.title))}</title>
    <meta name="description" content="${escape(say(page.description))}" />
    <link rel="canonical" href="${url}" />
${others}    <meta property="og:site_name" content="${escape(brand.name)}" />
    <meta property="og:type" content="website" />
    <meta property="og:locale" content="${language === "en" ? "en_IN" : language.replace("-", "_")}" />
    <meta property="og:title" content="${escape(titleIn(page.title))}" />
    <meta property="og:description" content="${escape(say(page.description))}" />
    <meta property="og:url" content="${url}" />
    <meta property="og:image" content="${siteUrl}/og-image.png" />
    <meta property="og:image:alt" content="${escape(`${brand.name}: ${brand.share}`)}" />
    <meta name="twitter:card" content="summary_large_image" />
    <meta name="theme-color" media="(prefers-color-scheme: light)" content="#FFFFFF" />
    <meta name="theme-color" media="(prefers-color-scheme: dark)" content="#08090A" />
    <link rel="icon" href="/icon.svg" type="image/svg+xml" />
    <link rel="preload" href="/fonts/inter-400-700.woff2" as="font" type="font/woff2" crossorigin />
${page.marketing ? '    <link rel="preload" href="/fonts/inter-display-600.woff2" as="font" type="font/woff2" crossorigin />\n' : ""}
    <script>${themeBoot}</script>
    <style>${CROSS_FADE}</style>
    <link rel="stylesheet" href="/${stylesheet}" />
${preloads.map((file) => `    <link rel="modulepreload" href="/${file}" />`).join("\n")}
  </head>
  <body data-api="${escape(env.VITE_API_URL ?? "")}" data-app="${escape(appUrl)}" data-report="/${reportEntry}"${page.islands.includes("motion") ? ` data-motion="/${motionEntry}"` : ""}>
${tighten(body)}
${table}${loaded.map((one) => `    <script type="module" src="/${one.entry}"></script>`).join("\n")}
  </body>
</html>
`;
}

/**
 * Moving between the website's pages: the page cross-fades and the header stays (View Transitions). In the page, not the style
 * sheet: asked for its styles before the sheet has come, a browser finds no rule, drops the fade and logs an error.
 */
const CROSS_FADE = "@media (prefers-reduced-motion:no-preference){@view-transition{navigation:auto}}";

const context = siteContext(env.VITE_API_URL, appUrl, hostUrl);

const { pages, renderPage, notFoundPage, say, speak } = (await import(
  new URL("../dist-site-ssr/render.js", import.meta.url).href
)) as {
  pages: (context: SiteContext) => PageDef[];
  renderPage: (page: PageDef, links: EntryLinks, apiUrl: string | null) => string;
  notFoundPage: () => PageDef;
  say: (text: string) => string;
  speak: (table: Record<string, string>) => void;
};

rmSync(dist, { recursive: true, force: true });
mkdirSync(dist, { recursive: true });
cpSync(`${siteDist}site-assets`, `${dist}site-assets`, { recursive: true });
// Source maps are never served (ADR 0036): they go to <dist>-sourcemaps/, which the control plane reads to name a
// JavaScript error's file and line.
const maps = here(`${process.env.IDLEO_WEBSITE_DIST ?? "dist-website"}-sourcemaps/site-assets/`);
rmSync(maps, { recursive: true, force: true });
mkdirSync(maps, { recursive: true });
for (const file of readdirSync(`${dist}site-assets`)) {
  if (file.endsWith(".map")) {
    renameSync(`${dist}site-assets/${file}`, `${maps}${file}`);
  }
}
// The motion build's files, beside the pages' own, and its source maps beside theirs.
cpSync(`${motionDist}site-assets/motion`, `${dist}site-assets/motion`, { recursive: true });
mkdirSync(`${maps}motion`, { recursive: true });
for (const file of readdirSync(`${dist}site-assets/motion`)) {
  if (file.endsWith(".map")) {
    renameSync(`${dist}site-assets/motion/${file}`, `${maps}motion/${file}`);
  }
}
// The font and the icon are the app's own files, shared by both builds.
cpSync(here("public"), dist, { recursive: true });
const all = pages(context);
const paths = new Set(all.map((page) => page.path));
for (const language of spoken) {
  speak(language === "en" ? {} : wordsOf(language));
  for (const page of pages(context)) {
    const at = `${dist}${folder(language)}${page.path}`;
    mkdirSync(at, { recursive: true });
    // A link to one of the website's own pages stays in the language.
    const body = renderPage(page, context.links, context.apiUrl).replace(
      /href="(\/[^"#]*)/g,
      (whole, path: string) => (paths.has(path) ? `href="${folder(language)}${path}` : whole),
    );
    writeFileSync(`${at}index.html`, document(page, body, language, say));
  }
}
speak({});
// Each release's signed list, to download and check, and the key that signs them (ADR 0094).
mkdirSync(`${dist}releases`, { recursive: true });
writeFileSync(`${dist}${RELEASE_KEY}`, context.releaseKey);
for (const release of context.releases) {
  const at = `${dist}${releasePath(release.version)}`;
  writeFileSync(`${at}latest.json`, Buffer.from(release.manifest, "base64"));
  writeFileSync(`${at}latest.json.sig`, `${release.signature}\n`);
  writeFileSync(`${at}SHA256SUMS`, release.files.map((file) => `${file.sha256}  ${file.name}\n`).join(""));
}
// A path the website doesn't have (served with a 404).
writeFileSync(
  `${dist}404.html`,
  document(notFoundPage(), renderPage(notFoundPage(), context.links, context.apiUrl)).replace(
    "</title>",
    '</title>\n    <meta name="robots" content="noindex" />',
  ),
);
// The old landing page: a permanent redirect where the host can send one (redirects.json, which scripts/serve.ts honours),
// and a page that sends the browser on where it can't, so an old link keeps working.
mkdirSync(`${dist}${OLD_LANDING}`, { recursive: true });
writeFileSync(
  `${dist}${OLD_LANDING}index.html`,
  `<!doctype html>\n<html lang="en-IN">\n  <head>\n    <meta charset="utf-8" />\n    <meta http-equiv="refresh" content="0; url=${LANDING}" />\n    <meta name="robots" content="noindex" />\n    <title>Moved</title>\n    <link rel="canonical" href="${siteUrl}${LANDING}" />\n  </head>\n  <body>\n    <p><a href="${LANDING}">This page has moved.</a></p>\n  </body>\n</html>\n`,
);
writeFileSync(`${dist}redirects.json`, `${JSON.stringify({ [OLD_LANDING]: LANDING }, null, 2)}\n`);
writeFileSync(`${dist}headers.json`, `${JSON.stringify(securityHeaders(csp, process.env), null, 2)}\n`);
// Cloudflare Pages' own rule files, from the same rules (ADR 0058).
writePagesConfig(dist);
const leftMaps = readdirSync(dist, { recursive: true }).filter((file) => String(file).endsWith(".map"));
if (leftMaps.length > 0) {
  throw new Error(`source maps left in the website, which would be served: ${leftMaps.join(", ")}`);
}

writeFileSync(
  `${dist}sitemap.xml`,
  `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${spoken
    .flatMap((language) =>
      all.map((page) => `  <url><loc>${siteUrl}${folder(language)}${page.path}</loc></url>`),
    )
    .join("\n")}\n</urlset>\n`,
);
writeFileSync(`${dist}robots.txt`, `User-agent: *\nAllow: /\n\nSitemap: ${siteUrl}/sitemap.xml\n`);
mkdirSync(`${dist}.well-known`, { recursive: true });
writeFileSync(
  `${dist}.well-known/security.txt`,
  securityTxt({
    contact: securityContact(),
    policy: `${siteUrl}${SECURITY}`,
    canonical: `${siteUrl}/.well-known/security.txt`,
    now: new Date(),
  }),
);
console.log(`build-site: ${all.length} public pages, ${context.docs.length} of them docs`);
