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
import { savedIdToken, savedUid } from "./firebase-saved";
import {
  AuthError,
  type AuthAdapter,
  type AuthState,
  type CompletedSignIn,
  type EmailSignIn,
  type PhoneSignIn,
  type WaysInActions,
} from "./types";

/**
 * Sign-in through Google Identity Platform (Firebase Auth), for staging and production (ADRs 0009, 0018, 0068): Google,
 * a code we email, a password (ADR 0084) and a code by SMS. The only files, with the other firebase-*.ts here, that may
 * import the Firebase SDK.
 *
 * The SDK keeps the session where it keeps it (IndexedDB) and refreshes ID tokens itself; our code never stores a
 * token, and reads the saved sign-in only while the SDK is still starting (firebase-saved.ts). The popup and email code
 * loads only when someone signs in, so the signed-in screens don't carry it.
 */

/**
 * The address a sign-in link was sent to, so the same device needn't ask again. Not a credential. No link is sent any more
 * (ADR 0084): the smoke test makes its own, and says here whose it is.
 */
const EMAIL_KEY = "idleo.emailForSignIn";

function forgetEmail(): void {
  try {
    localStorage.removeItem(EMAIL_KEY);
  } catch {
    // Storage is blocked, so nothing was kept.
  }
}

function rememberedEmail(): string | null {
  try {
    return localStorage.getItem(EMAIL_KEY);
  } catch {
    return null;
  }
}

/** Which sites have phone sign-in and Account's ways in (ADR 0068); written in by the build, so the others leave them out. */
const PHONE = (import.meta.env.IDLEO_WEB_SITE ?? "app") !== "admin";
const WAYS_IN = (import.meta.env.IDLEO_WEB_SITE ?? "app") === "app";
/** Whether a screen is drawn from the saved sign-in before the SDK has checked it: not the console's, whose first load has
 * no room for it. */
const DRAWS_FROM_SAVED = (import.meta.env.IDLEO_WEB_SITE ?? "app") !== "admin";

export function createFirebaseAdapter(): AuthAdapter {
  const app = initializeApp({
    apiKey: config.firebase.apiKey,
    authDomain: config.firebase.authDomain,
    projectId: config.firebase.projectId,
  });
  const auth: Auth = initializeAuth(app, { persistence: indexedDBLocalPersistence });
  // Phone codes and linking load only when someone uses them (ADR 0068). Phone sign-in is on the renter app and the host
  // site, linking on the renter app only: Firebase's phone code shares a module with the rest of its sign-in, so a site that
  // offers it carries about 1 KB more on every first load (the host site's budget was raised for it), and linking more again.
  // The admin site has neither.
  let email: Promise<EmailSignIn> | null = null;
  let phone: Promise<PhoneSignIn> | null = null;
  let waysIn: Promise<WaysInActions> | null = null;

  return {
    watch(onChange: (state: AuthState) => void) {
      let told = false;
      // Whose sign-in is saved, at once, so their screen is drawn while the SDK checks it; its own word, once it has one,
      // is the last.
      if (DRAWS_FROM_SAVED) {
        void savedUid(config.firebase.apiKey).then((uid) => {
          if (uid !== null && !told) {
            onChange({ status: "loading", uid });
          }
        });
      }
      return onIdTokenChanged(auth, (user) => {
        told = true;
        onChange(
          user
            ? { status: "signed-in", user: { uid: user.uid, email: user.email } }
            : { status: "signed-out", reason: null },
        );
      });
    },
    async signInWithGoogle() {
      const { signInWithGoogle } = await import("./firebase-sign-in");
      await signInWithGoogle(auth);
    },
    email() {
      return (email ??= import("./firebase-email").then((module) => module.firebaseEmail(auth)));
    },
    isSignInReturn(url) {
      return isSignInWithEmailLink(auth, url);
    },
    async completeSignIn(url, typed): Promise<CompletedSignIn> {
      if (!isSignInWithEmailLink(auth, url)) {
        throw new AuthError("not-a-link");
      }
      const address = typed ?? rememberedEmail();
      if (address === null) {
        // Opened on another device, or storage was cleared: ask which address the link was sent to.
        return { kind: "needs-email" };
      }
      const { completeEmailLink } = await import("./firebase-sign-in");
      await completeEmailLink(auth, address, url);
      forgetEmail();
      return { kind: "signed-in" };
    },
    phone() {
      return PHONE
        ? (phone ??= import("./firebase-phone").then((module) => module.firebasePhone(auth)))
        : Promise.reject(new AuthError("unknown"));
    },
    waysIn() {
      return WAYS_IN
        ? (waysIn ??= import("./firebase-ways-in").then((module) => module.firebaseWaysIn(auth)))
        : Promise.reject(new AuthError("unknown"));
    },
    async getIdToken(forceRefresh) {
      // While the SDK is still finding out who's here, the token it saved will do (firebase-saved.ts). A forced refresh
      // is the SDK's own, after the API refused what was sent.
      if (!forceRefresh && !auth.currentUser) {
        const saved = await savedIdToken(config.firebase.apiKey);
        if (saved) {
          return saved;
        }
      }
      // The saved sign-in is read from IndexedDB after the page starts; until then there's no current user even for
      // someone signed in, and a request made meanwhile would sign them out as expired.
      await auth.authStateReady();
      return (await auth.currentUser?.getIdToken(forceRefresh)) ?? null;
    },
    async signOut() {
      await signOut(auth);
    },
  };
}
