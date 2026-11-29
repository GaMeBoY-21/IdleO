/**
 * Loads the marketing pages' motion (web/DESIGN.md "Marketing expression"), a build of its own (src/motion/,
 * vite.motion.config.ts) whose entry scripts/build-site.ts names in the body's `data-motion`, once the page has loaded
 * and the browser is idle. The page is whole without it: if it fails to load, nothing changes.
 */
const url = document.body.dataset.motion;
const begin = () =>
  void import(/* @vite-ignore */ `${url}`).then((motion: { start: () => void }) => motion.start(), Boolean);
if (url) {
  addEventListener(
    "load",
    () => ("requestIdleCallback" in window ? requestIdleCallback(begin) : setTimeout(begin, 99)),
    {
      once: true,
    },
  );
}
