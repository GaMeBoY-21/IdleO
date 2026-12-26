import { type Auth, EmailAuthProvider, signInWithCredential, updatePassword } from "firebase/auth";
import { firebaseErrorCode } from "./firebase-errors";
import { completeEmailLink, linkOf } from "./firebase-sign-in";
import { AuthError, type EmailSignIn } from "./types";

/** Every way an email and a password don't sign in: one answer, so which it was isn't said. `login-blocked` is ours, below. */
const REFUSED = [
  "auth/invalid-credential",
  "auth/invalid-login-credentials",
  "auth/wrong-password",
  "auth/user-not-found",
  "auth/user-disabled",
  "auth/invalid-email",
  "auth/login-blocked",
];

/**
 * Signing in by email (ADR 0084), loaded only when someone does. A code is ours: our API gives the provider's own link code for
 * it, which finishes here, so the provider has the email proved. A password goes to the provider and nowhere else.
 */
export function firebaseEmail(auth: Auth): EmailSignIn {
  return {
    async withCode(email, linkCode) {
      await completeEmailLink(auth, email, linkOf(auth, linkCode));
    },

    async withPassword(email, password) {
      // Anyone can make a password account for an address that isn't theirs, by calling the provider directly. It has never
      // proved the address, so it isn't let in, and hears what a wrong password hears.
      const stop = auth.beforeAuthStateChanged((user) => {
        if (user && !user.emailVerified) {
          throw new AuthError("wrong-password");
        }
      });
      try {
        await signInWithCredential(auth, EmailAuthProvider.credential(email, password));
      } catch (error) {
        const code = typeof error === "object" && error && "code" in error ? String(error.code) : "";
        throw REFUSED.includes(code) ? new AuthError("wrong-password", error) : firebaseErrorCode(error);
      } finally {
        stop();
      }
    },

    async setPassword(password) {
      if (!auth.currentUser) {
        throw new AuthError("sign-in-again");
      }
      try {
        await updatePassword(auth.currentUser, password);
      } catch (error) {
        throw firebaseErrorCode(error);
      }
    },
  };
}
