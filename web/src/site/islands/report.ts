import { startReporting } from "@/telemetry/report";

/**
 * What real visits meet, and JavaScript errors, reported to the control plane (ADR 0036): added by vitals.ts, once the
 * page has loaded and painted and the browser is idle, and only for a visitor whose browser doesn't ask not to be tracked.
 */
const api = document.body.dataset.api;
if (api) {
  startReporting({ api, app: "site", release: import.meta.env.IDLEO_RELEASE || "development" });
}
