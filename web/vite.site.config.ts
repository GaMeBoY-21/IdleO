import tailwindcss from "@tailwindcss/vite";
import { fileURLToPath } from "node:url";
import { defineConfig } from "vite";
import { domain } from "./scripts/domain.ts";
import { words } from "./scripts/words-plugin.ts";

/**
 * The public pages' own build (ADR 0029), apart from the app's (vite.config.ts) so that nothing of the app can be in
 * it: its modules are only what src/site/ imports. The client build makes the style sheet, Pricing's and Earn's small
 * scripts and every page's vitals script (ADR 0036) and Appearance switch;
 * `vite build --config vite.site.config.ts --ssr src/site/render.tsx` makes the module that draws the pages, which
 * scripts/build-site.ts runs. Files go under /site-assets/, so they never meet the app's /assets/.
 */
export default defineConfig({
  plugins: [words({ inPage: true }), tailwindcss()],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  // The fonts are the app's own, copied beside every build by the app's build; nothing else is public.
  publicDir: false,
  // The release real visits' vitals and errors name (ADR 0036).
  define: {
    "import.meta.env.IDLEO_RELEASE": JSON.stringify(process.env.IDLEO_RELEASE ?? "development"),
    "import.meta.env.IDLEO_DOMAIN": JSON.stringify(domain()),
  },
  build: {
    outDir: process.env.IDLEO_SITE_DIST ?? "dist-site",
    target: "es2022",
    manifest: true,
    assetsDir: "site-assets",
    // Made but never served: scripts/build-site.ts moves them out (ADR 0036).
    sourcemap: "hidden",
    cssCodeSplit: true,
    rollupOptions: {
      input: {
        site: "src/site/site.css",
        pricing: "src/site/islands/pricing.ts",
        gpus: "src/site/islands/gpus.ts",
        landing: "src/site/islands/landing.ts",
        motion: "src/site/islands/motion.ts",
        earn: "src/site/islands/earn.ts",
        contact: "src/site/islands/contact.ts",
        reading: "src/site/islands/reading.ts",
        grievance: "src/site/islands/grievance.ts",
        schemaLinks: "src/site/islands/schemaLinks.ts",
        vitals: "src/site/islands/vitals.ts",
        report: "src/site/islands/report.ts",
        theme: "src/site/islands/theme.ts",
      },
    },
  },
});
