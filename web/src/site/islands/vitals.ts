import { holdEarlyErrors } from "@/telemetry/early-errors";
import { privacyAsked } from "@/telemetry/privacy";
import { painted } from "../painted";

/**
 * Every public page's one small script (ADR 0036): what real visits meet, and JavaScript errors, sent to the control
 * plane once the page has loaded, its largest paint is in and the browser is idle, so the reporting never slows the page it
 * measures (a quick page has loaded before it is first painted, and what is asked for then counts against the paint). A visitor
 * whose browser asks not to be tracked (Do Not Track or Global Privacy Control) sends nothing at all.
 */
const { api, report } = document.body.dataset;
if (api && report && !privacyAsked(navigator)) {
  holdEarlyErrors();
  // The reporter (report.ts, which scripts/build-site.ts names in the body's `data-report`) as a module script: import()
  // would bring Vite's preload helper, 1.5 KB, onto every page.
  const start = () => {
    const script = document.createElement("script");
    script.type = "module";
    script.src = report;
    document.head.append(script);
  };
  const whenIdle = () =>
    "requestIdleCallback" in window ? requestIdleCallback(start) : setTimeout(start, 0);
  const loaded = new Promise<void>((resolve) => {
    if (document.readyState === "complete") {
      resolve();
    } else {
      window.addEventListener("load", () => resolve(), { once: true });
    }
  });
  void Promise.all([loaded, painted]).then(whenIdle);
}
