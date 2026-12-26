import { UserManager, type User } from "oidc-client-ts";
import { config } from "@/config";
import { IndexedDbStore } from "./indexeddb-store";
import { AuthError, type AuthAdapter, type AuthState, type CompletedSignIn } from "./types";

/**
 * Sign-in against the local development sign-in server (ADRs 0013, 0018), for local runs and the end-to-end
 * test only: a build for staging or production refuses this adapter (src/build-settings.ts). The Firebase
 * emulator would issue unsigned tokens, which the control plane rightly refuses; this server signs real ones.
 *
 * It signs in anyone as anyone, so it only signs in invented @example.com addresses, and the ways in are the same as
 * everywhere (ADR 0084): our API's code, which arrives in the local mailbox; a password, kept as a hash in a cookie of this
 * browser's, which localhost's sites share; and Google, which signs in local-google@example.com.
 * The address's local part becomes the user (the server's `login_hint` mapping in control-plane/local-sign-in.json).
 * A phone number signs in at once too, once any six-digit code is typed, as the user `phone-<its digits>` (ADR 0068);
 * the local server can't link one account to another way in, so adding one says so.
 */

const DOMAIN = "@example.com";
const GOOGLE_USER = "local-google";
const PASSWORDS_COOKIE = "idleo-local-passwords";

/** The local passwords: each address's hash. Invented addresses on this computer only. */
function localPasswords(): Record<string, string> {
  const kept = document.cookie.split("; ").find((one) => one.startsWith(`${PASSWORDS_COOKIE}=`));
  try {
    return JSON.parse(decodeURIComponent(kept?.slice(PASSWORDS_COOKIE.length + 1) ?? "{}")) as Record<
      string,
      string
    >;
  } catch {
    return {};
  }
}

function keepLocalPassword(email: string, hash: string | null): void {
  const others = Object.entries(localPasswords()).filter(([owner]) => owner !== email);
  const next = Object.fromEntries(hash === null ? others : [...others, [email, hash]]);
  document.cookie = `${PASSWORDS_COOKIE}=${encodeURIComponent(JSON.stringify(next))}; path=/; max-age=2592000; samesite=lax`;
}

async function hashOf(email: string, password: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`${email}\n${password}`));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function stateOf(user: User | null): AuthState {
  if (!user || user.expired) {
    return { status: "signed-out", reason: null };
  }
  const email = typeof user.profile.email === "string" ? user.profile.email : null;
  return { status: "signed-in", user: { uid: user.profile.sub, email } };
}

export function createOidcAdapter(): AuthAdapter {
  const manager = new UserManager({
    authority: config.oidc.issuer,
    client_id: config.oidc.clientId,
    redirect_uri: `${window.location.origin}/sign-in/finish/`,
    response_type: "code",
    scope: "openid",
    loadUserInfo: false,
    automaticSilentRenew: false,
    userStore: new IndexedDbStore(),
  });

  // auth_time is when this sign-in happened, as Identity Platform's tokens carry it; the development server copies it
  // into the token (control-plane/local-sign-in.json), so deleting an account can ask for a fresh sign-in locally too.
  const redirect = (localPart: string, extra: Record<string, string> = {}) =>
    manager.signinRedirect({
      login_hint: localPart,
      extraTokenParams: { login_hint: localPart, auth_time: String(Math.floor(Date.now() / 1000)), ...extra },
    });
  /** Signs in as an address, and stays waiting while the page leaves for the sign-in server. */
  const redirectAs = async (email: string): Promise<never> => {
    const address = email.trim().toLowerCase();
    if (!address.endsWith(DOMAIN) || address.length === DOMAIN.length) {
      throw new AuthError("invalid-email");
    }
    await redirect(address.slice(0, -DOMAIN.length));
    return new Promise<never>(() => undefined);
  };
  const signedInAs = async (): Promise<string> => {
    const email = stateOf(await manager.getUser());
    if (email.status !== "signed-in" || email.user.email === null) {
      throw new AuthError("sign-in-again");
    }
    return email.user.email.toLowerCase();
  };
  const notHere = (): never => {
    throw new AuthError("unavailable-locally");
  };

  return {
    watch(onChange) {
      let stopped = false;
      const report = (user: User | null) => {
        if (!stopped) {
          onChange(stateOf(user));
        }
      };
      void manager.getUser().then(report);
      const loaded = (user: User) => report(user);
      const unloaded = () => report(null);
      manager.events.addUserLoaded(loaded);
      manager.events.addUserUnloaded(unloaded);
      manager.events.addAccessTokenExpired(unloaded);
      return () => {
        stopped = true;
        manager.events.removeUserLoaded(loaded);
        manager.events.removeUserUnloaded(unloaded);
        manager.events.removeAccessTokenExpired(unloaded);
      };
    },
    async signInWithGoogle() {
      await redirect(GOOGLE_USER, { sign_in: "google" });
    },
    // Phone sign-in works locally (any six-digit code); linking ways in is the provider's, which the local server hasn't.
    phone: () =>
      Promise.resolve({
        sendPhoneCode(phoneNumber) {
          if (!/^\+[1-9]\d{6,14}$/.test(phoneNumber)) {
            return Promise.reject(new AuthError("invalid-phone"));
          }
          return Promise.resolve({
            async confirm(code: string) {
              if (!/^\d{6}$/.test(code)) {
                throw new AuthError("wrong-code");
              }
              await redirect(`phone-${phoneNumber.slice(1)}`, { sign_in: "phone", phone: phoneNumber });
            },
          });
        },
      }),
    waysIn: () =>
      Promise.resolve({
        linkGoogle: notHere,
        linkEmail: notHere,
        confirmEmail: redirectAs,
        passwordRemoved: async () => keepLocalPassword(await signedInAs(), null),
        linkPhone: notHere,
        changePhone: notHere,
        changeEmail: notHere,
        unlink: notHere,
      }),
    email: () =>
      Promise.resolve({
        withCode: redirectAs,
        async withPassword(email, password) {
          const address = email.trim().toLowerCase();
          if (localPasswords()[address] !== (await hashOf(address, password))) {
            throw new AuthError("wrong-password");
          }
          await redirectAs(address);
        },
        async setPassword(password) {
          const address = await signedInAs();
          keepLocalPassword(address, await hashOf(address, password));
        },
      }),
    isSignInReturn(url) {
      const params = new URL(url).searchParams;
      return params.has("code") && params.has("state");
    },
    async completeSignIn(url): Promise<CompletedSignIn> {
      try {
        await manager.signinRedirectCallback(url);
        return { kind: "signed-in" };
      } catch (error) {
        throw new AuthError("link-used", error);
      }
    },
    async getIdToken() {
      // The local server's tokens last an hour and aren't refreshed; an expired one means signing in again.
      const user = await manager.getUser();
      return user && !user.expired && user.id_token ? user.id_token : null;
    },
    async signOut() {
      await manager.removeUser();
    },
  };
}
