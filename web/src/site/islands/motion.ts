/**
 * Loads the marketing pages' motion (web/DESIGN.md "Marketing expression"), a build of its own (src/motion/,
 * vite.motion.config.ts) whose entry scripts/build-site.ts names in the body's `data-motion`, once the page has loaded
 * and the browser is idle: a module script, from the site's own origin, which starts itself. The page is whole without
 * it: if it fails to load, nothing changes. (A script element rather than import(), which would bring Vite's preload
 * helper, 1.5 KB, onto every page.)
 */
const url = document.body.dataset.motion;
const begin = () => {
  const script = document.createElement("script");
  script.type = "module";
  script.src = url!;
  document.head.append(script);
};
if (url) {
  addEventListener(
    "load",
    // A browser that is never idle (a slow device) still gets it within two seconds, so the light field can find it
    // can't keep up and hand over to its still frame.
    () =>
      "requestIdleCallback" in window ? requestIdleCallback(begin, { timeout: 2000 }) : setTimeout(begin, 99),
    {
      once: true,
    },
  );
}
