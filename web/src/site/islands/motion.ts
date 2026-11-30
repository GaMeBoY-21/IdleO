/**
 * Loads the marketing pages' motion (web/DESIGN.md "Marketing expression"), a build of its own (src/motion/,
 * vite.motion.config.ts) whose entry scripts/build-site.ts names in the body's `data-motion`, once the page has loaded,
 * its largest paint has happened, and the browser is idle: a module script, from the site's own origin, which starts
 * itself. Waiting for the paint means none of its files can arrive before it, however slow the device or busy the
 * machine, so they never count against the page's largest paint. The page is whole without it: if it fails to load,
 * nothing changes. (A script element rather than import(), which would bring Vite's preload helper onto every page.)
 */
const url = document.body.dataset.motion;
const begin = () => {
  const script = document.createElement("script");
  script.type = "module";
  script.src = url!;
  document.head.append(script);
};
/** The browser's largest paint; straight away where it doesn't report one, and within three seconds where it never does
 * (a page opened in a background tab). */
const painted = new Promise<void>((resolve) => {
  if (!PerformanceObserver.supportedEntryTypes.includes("largest-contentful-paint")) {
    resolve();
    return;
  }
  setTimeout(resolve, 3000);
  new PerformanceObserver((_, observer) => {
    observer.disconnect();
    resolve();
  }).observe({ type: "largest-contentful-paint", buffered: true });
});
const loaded = new Promise<void>((resolve) =>
  document.readyState === "complete" ? resolve() : addEventListener("load", () => resolve(), { once: true }),
);
if (url) {
  void Promise.all([loaded, painted]).then(() =>
    // A browser that is never idle (a slow device) still gets it within two seconds, so the light field can find it
    // can't keep up and hand over to its still frame.
    "requestIdleCallback" in window ? requestIdleCallback(begin, { timeout: 2000 }) : setTimeout(begin, 99),
  );
}
