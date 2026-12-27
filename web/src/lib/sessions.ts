import type { Session } from "@/api/queries";
import { gpusHref } from "./gpu-links";

/** What a session has cost so far: what's been charged, plus what's accrued since the last settlement. */
export const costSoFar = (session: Pick<Session, "chargedPaise" | "accruedPaise">) =>
  session.chargedPaise + session.accruedPaise;

/** A setup: the template, its settings and its data, which "Run again" offers each once. */
const setupKey = (session: Session) =>
  JSON.stringify([session.templateId, session.params, session.presets, session.inputs]);

/** The renter's last distinct setups, newest first. */
export function lastSetups(sessions: Session[], count: number): Session[] {
  const seen = new Set<string>();
  return sessions
    .filter((session) => {
      const key = setupKey(session);
      if (seen.has(key)) {
        return false;
      }
      seen.add(key);
      return true;
    })
    .slice(0, count);
}

/** Run again: the GPUs that can run it, and whichever is picked starts from this session's setup. */
export const runAgainHref = (session: Pick<Session, "id" | "templateId">): string =>
  gpusHref({ template: session.templateId, from: session.id });
