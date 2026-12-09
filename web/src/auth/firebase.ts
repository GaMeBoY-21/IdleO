import { initializeApp } from "firebase/app";
import {
  type Auth,
  indexedDBLocalPersistence,
  initializeAuth,
  isSignInWithEmailLink,
  onIdTokenChanged,
  signOut,
} from "firebase/auth";
import { config } from "@/config";
import { AuthError, type AuthAdapter, type AuthState, type CompletedSignIn } from "./types";

/**
 * Sign-in through Google Identity Platform (Firebase Auth), for staging and production (ADRs 0009, 0018, 0068): Google,
 * a passwordless email link and a code by SMS. The only files, with firebase-sign-in.ts and firebase-ways-in.ts, that
 * may import the Firebase SDK.
 *
 * The SDK keeps the session where it keeps it (IndexedDB) and refreshes ID tokens itself; our code never stores a
 * token. The popup and email-link code loads only when someone signs in, so the signed-in screens don't carry it.
 */

/** The address an email link was sent to, so the same device needn't ask again. Not a credential. */
const EMAIL_KEY = "idleo.emailForSignIn";
/** The address a link to add it was sent to (ADR 0068), likewise. */
const LINK_KEY = "idleo.emailToLink";

function rememberEmail(email: string | null, key = EMAIL_KEY): void {
  try {
    if (email === null) {
      localStorage.removeItem(key);
    } else {
      localStorage.setItem(key, email);
    }
  } catch {
    // Storage is blocked: the person is asked for their email when they open the link.
  }
}

function rememberedEmail(key = EMAIL_KEY): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

export function createFirebaseAdapter(): AuthAdapter {
  const app = initializeApp({
    apiKey: config.firebase.apiKey,
    authDomain: config.firebase.authDomain,
    projectId: config.firebase.projectId,
  });
  const auth: Auth = initializeAuth(app, { persistence: indexedDBLocalPersistence });
  // Phone codes and linking load only when someone uses them (ADR 0068).
  let waysIn: Promise<ReturnType<typeof import("./firebase-ways-in").firebaseWaysIn>> | null = null;
  const ways = () => (waysIn ??= import("./firebase-ways-in").then((module) => module.firebaseWaysIn(auth)));

  return {
    watch(onChange: (state: AuthState) => void) {
      return onIdTokenChanged(auth, (user) =>
        onChange(
          user
            ? { status: "signed-in", user: { uid: user.uid, email: user.email } }
            : { status: "signed-out", reason: null },
        ),
      );
    },
    async signInWithGoogle() {
      const { signInWithGoogle } = await import("./firebase-sign-in");
      await signInWithGoogle(auth);
    },
    async sendEmailLink(email, returnUrl) {
      const { sendEmailLink } = await import("./firebase-sign-in");
      await sendEmailLink(auth, email, returnUrl);
      rememberEmail(email);
      return { kind: "sent" };
    },
    isSignInReturn(url) {
      return isSignInWithEmailLink(auth, url);
    },
    async completeSignIn(url, email): Promise<CompletedSignIn> {
      if (!isSignInWithEmailLink(auth, url)) {
        throw new AuthError("not-a-link");
      }
      const address = email ?? rememberedEmail();
      if (address === null) {
        // Opened on another device, or storage was cleared: ask which address the link was sent to.
        return { kind: "needs-email" };
      }
      const { completeEmailLink } = await import("./firebase-sign-in");
      await completeEmailLink(auth, address, url);
      rememberEmail(null);
      return { kind: "signed-in" };
    },
    async sendPhoneCode(phoneNumber) {
      return (await ways()).sendPhoneCode(phoneNumber);
    },
    async linkGoogle(loginHint) {
      await (await ways()).linkGoogle(loginHint);
    },
    async linkEmail(email, returnUrl) {
      await (await ways()).linkEmail(email, returnUrl);
      rememberEmail(email, LINK_KEY);
      return { kind: "sent" };
    },
    async completeLinkEmail(url) {
      const address = rememberedEmail(LINK_KEY);
      if (address === null || !isSignInWithEmailLink(auth, url)) {
        throw new AuthError("not-a-link");
      }
      await (await ways()).completeLinkEmail(address, url);
      rememberEmail(null, LINK_KEY);
    },
    async linkPhone(phoneNumber) {
      return (await ways()).linkPhone(phoneNumber);
    },
    async changePhone(phoneNumber) {
      return (await ways()).changePhone(phoneNumber);
    },
    async changeEmail(email, returnUrl) {
      await (await ways()).changeEmail(email, returnUrl);
    },
    async unlink(way) {
      await (await ways()).unlink(way);
    },
    async getIdToken(forceRefresh) {
      return (await auth.currentUser?.getIdToken(forceRefresh)) ?? null;
    },
    async signOut() {
      await signOut(auth);
    },
  };
}
