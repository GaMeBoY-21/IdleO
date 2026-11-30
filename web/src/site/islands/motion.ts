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
    () => ("requestIdleCallback" in window ? requestIdleCallback(begin) : setTimeout(begin, 99)),
    {
      once: true,
    },
  );
}
