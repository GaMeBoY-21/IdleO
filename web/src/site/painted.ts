/**
 * The page's largest paint, as the browser reports it: what a page can be read without (live figures, the motion) asks for
 * nothing until then, so it never counts against the paint, however slow the device. Two frames aren't enough: the browser
 * presents a frame after running them. Straight away where a browser doesn't report it, and within three seconds where it never
 * does (a page opened in a background tab).
 */
export const painted = new Promise<void>((resolve) => {
  const type = "largest-contentful-paint";
  if (PerformanceObserver.supportedEntryTypes.includes(type)) {
    new PerformanceObserver(() => resolve()).observe({ type, buffered: true });
    setTimeout(resolve, 3000);
  } else {
    resolve();
  }
});
