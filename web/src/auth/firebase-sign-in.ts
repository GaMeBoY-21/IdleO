import {
  type Auth,
  browserPopupRedirectResolver,
  GoogleAuthProvider,
  signInWithEmailLink,
  signInWithPopup,
} from "firebase/auth";
import { firebaseErrorCode } from "./firebase-errors";
import { AuthError } from "./types";

/** The sign-in actions, loaded only on the sign-in screens (ADR 0018). */

export async function signInWithGoogle(auth: Auth): Promise<void> {
  try {
    await signInWithPopup(auth, new GoogleAuthProvider(), browserPopupRedirectResolver);
  } catch (error) {
    throw firebaseErrorCode(error);
  }
}

/** The sign-in link our API's code stands for (ADR 0084), as the SDK reads one: it needs only these of its parts. */
export function linkOf(auth: Auth, linkCode: string): string {
  const parts = new URLSearchParams({
    mode: "signIn",
    oobCode: linkCode,
    apiKey: auth.app.options.apiKey ?? "",
  });
  return `https://${auth.app.options.authDomain}/__/auth/action?${parts}`;
}

export async function completeEmailLink(auth: Auth, email: string, url: string): Promise<void> {
  try {
    await signInWithEmailLink(auth, email, url);
  } catch (error) {
    const mapped = firebaseErrorCode(error);
    // An address that doesn't match the link comes back as invalid-email.
    throw mapped.code === "invalid-email" ? new AuthError("wrong-email", error) : mapped;
  }
}
