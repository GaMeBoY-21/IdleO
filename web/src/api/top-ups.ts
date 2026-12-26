import { say } from "virtual:words";
import { useServiceStatus } from "./status";

/**
 * Whether someone can add credit: the one rule, for every screen that offers it (ADR 0070). `held` while a country is
 * open on free credit only, until there's someone to take the money; `loading` until the service's status is in, when a
 * screen offers nothing yet rather than taking it away again. A status that can't be had offers it: the server refuses
 * a payment it can't take. `enabled` false doesn't ask, for a screen it may not matter to.
 */
export function useTopUps(enabled = true): "open" | "held" | "loading" {
  const status = useServiceStatus(enabled);
  if (status.data) {
    return status.data.held.includes("topups") ? "held" : "open";
  }
  return status.isError ? "open" : "loading";
}

/** Where credit comes from while top-ups are held, for someone who has none. */
export const askForCredit = () =>
  say("IdleO gives you free credit during the pilot. Ask the person who invited you.");
