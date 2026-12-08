import { say } from "virtual:words";
import { painted } from "../painted";

/**
 * The footer's status line (ADR 0056): whether IdleO is in maintenance, or any part of it is paused, from GET
 * /v1/public/status once the page has painted, in the words the control plane gives. Its line keeps its height from the
 * start, so filling it moves nothing. Without an answer it says nothing rather than guess. Plain script, bundled with
 * the footer's Appearance switch.
 */
export interface PublicStatus {
  maintenance: boolean;
  paused: { flag: string; message: string; until?: string | null }[];
}

/** What the line says for `status`; `fine` is the page's own words for nothing paused, with the product's name. */
export function statusLine(status: PublicStatus, fine: string): string {
  if (status.paused.length === 0) {
    return fine;
  }
  return status.paused.map((part) => part.message).join(" ");
}

const line = document.querySelector<HTMLElement>("[data-status]");
const api = line?.dataset.api;

if (line && api) {
  void painted
    .then(() => fetch(`${api}/v1/public/status`, { signal: AbortSignal.timeout(10_000) }))
    .then((response) => response.json() as Promise<PublicStatus>)
    .then((status) => {
      line.textContent = say(statusLine(status, line.dataset.fine ?? ""));
    })
    // An error's answer has no parts to name, so it ends here too, and the line says nothing.
    .catch(() => undefined);
}
