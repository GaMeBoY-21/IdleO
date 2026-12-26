import type { QueryClient } from "@tanstack/react-query";
import { api, data } from "@/api/client";
import { keys } from "@/api/queries";
import { config } from "@/config";
import { keptInvite } from "@/lib/invite";
import { agreeStep, safeNext, step } from "./steps";

export { safeNext };

const WELCOMED_KEY = "idleo.welcomed";
const NEW_ACCOUNT_MS = 10 * 60_000;

/**
 * Where to go once someone has signed in: first the Terms and privacy notice, until the ones in force are agreed to
 * (ADR 0037); then choosing a username, until the account has one (ADR 0077); then an account that hasn't entered an
 * invite code goes to the invite step (ADR 0024), where the code of a link they opened is used by itself; a brand-new
 * account then sees the one-screen welcome; everyone else goes where they were headed. The first GET /v1/me creates
 * the account on the server.
 */
export async function destinationAfterSignIn(client: QueryClient, next: string | null): Promise<string> {
  const me = await client.query({ queryKey: keys.me, queryFn: () => data(api.GET("/v1/me")) });
  if (!me.notices.accepted) {
    return agreeStep(next);
  }
  if (me.username == null) {
    return step("/username/", next);
  }
  if (me.status === "waiting") {
    return step("/invite/", next);
  }
  // Someone already in who came by an invite's link is told so, and its code stays unspent.
  if (keptInvite() !== null) {
    return step("/join/", next);
  }
  // The welcome is the renter app's: a new host's home has its own first steps, and the admin site none.
  const isNew = Date.now() - new Date(me.createdAt).getTime() < NEW_ACCOUNT_MS;
  if (config.site === "app" && isNew && !wasWelcomed(me.id)) {
    return "/welcome/";
  }
  return safeNext(next);
}

export function markWelcomed(userId: string): void {
  try {
    localStorage.setItem(WELCOMED_KEY, userId);
  } catch {
    // A blocked store only means the welcome could show once more.
  }
}

function wasWelcomed(userId: string): boolean {
  try {
    return localStorage.getItem(WELCOMED_KEY) === userId;
  } catch {
    return false;
  }
}
