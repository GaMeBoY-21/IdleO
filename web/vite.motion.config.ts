import { fileURLToPath } from "node:url";
import { defineConfig } from "vite";
import { words } from "./scripts/words-plugin.ts";

/**
 * The marketing pages' motion (web/DESIGN.md "Marketing expression"), a build of its own beside the public pages'
 * (vite.site.config.ts): three.js, GSAP and Lenis are hundreds of kilobytes, and the public pages' own scripts stay a few.
 * Its one entry, src/motion/index.ts, is loaded by src/site/islands/motion.ts after the page has painted; the light field,
 * its still frame and the scroll's feel are chunks of their own, fetched only when needed. Its files go under
 * /site-assets/motion/ on the website's own origin, so the pages' Content Security Policy needs nothing new.
 * scripts/build-site.ts copies them into the website and names the entry on the pages that load it.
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
    // three.js is one large module by design; it loads after the page has painted, in its own chunk.
    chunkSizeWarningLimit: 800,
    rollupOptions: {
      input: { motion: "src/motion/index.ts" },
      preserveEntrySignatures: "exports-only",
    },
  },
});
