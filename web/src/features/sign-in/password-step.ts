import type { QueryClient } from "@tanstack/react-query";
import { api, data } from "@/api/client";
import { keys } from "@/api/queries";

/**
 * What a code by email was asked for (ADR 0084): to make an account, to get back in without a password, or just to sign in.
 * It decides whether "Choose a password" comes after it.
 */
export type CodeFor = "create" | "forgot" | "sign-in";

/** Kept for this tab only: the local sign-in server takes the page away and back between the code and the step. */
const KEY = "idleo.passwordStep";
const NEW_ACCOUNT_MS = 10 * 60_000;

/** Before finishing with a code: what it was for. Null when that failed. */
export function rememberCodeFor(what: CodeFor | null): void {
  try {
    if (what === null) {
      sessionStorage.removeItem(KEY);
    } else {
      sessionStorage.setItem(KEY, what);
    }
  } catch {
    // Storage is blocked: the step is skipped, and Account has it.
  }
}

/**
 * Whether to ask for a password before going on: once, after a code, when they forgot theirs, or when the account is new and
 * has none. The account's email is proved by then.
 */
export async function asksForPassword(client: QueryClient): Promise<boolean> {
  let what: string | null = null;
  try {
    what = sessionStorage.getItem(KEY);
  } catch {
    // As above.
  }
  rememberCodeFor(null);
  if (
    what === null ||
    import.meta.env.IDLEO_WEB_SITE === "admin" ||
    import.meta.env.IDLEO_PASSWORD_SIGN_IN === "off"
  ) {
    return false;
  }
  if (what === "forgot") {
    return true;
  }
  const me = await client.query({ queryKey: keys.me, queryFn: () => data(api.GET("/v1/me")) });
  const isNew = Date.now() - new Date(me.createdAt).getTime() < NEW_ACCOUNT_MS;
  return !me.signIn.password && (isNew || what === "create");
}
