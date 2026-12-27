import { fileURLToPath } from "node:url";
import { defineConfig } from "vite";
import { words } from "./scripts/words-plugin.ts";

/**
 * The home page's planet (ADR 0086), a build of its own beside the public pages' (vite.site.config.ts), so nothing of it is
 * on a page before the page has painted: src/site/islands/motion.ts loads its one entry, src/motion/index.ts, after that.
 * Its files go under /site-assets/motion/ on the website's own origin, so the pages' Content Security Policy needs nothing
 * new. scripts/build-site.ts copies them into the website and names the entry on the page; scripts/site-size.ts caps it.
 */
export default defineConfig({
  plugins: [words({ inPage: true })],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  publicDir: false,
  build: {
    outDir: `${process.env.IDLEO_SITE_DIST ?? "dist-site"}-motion`,
    emptyOutDir: true,
    target: "es2022",
    manifest: true,
    assetsDir: "site-assets/motion",
    // Made but never served: scripts/build-site.ts moves them out (ADR 0036).
    sourcemap: "hidden",
    rollupOptions: {
      input: { motion: "src/motion/index.ts" },
      preserveEntrySignatures: "exports-only",
    },
  },
});
