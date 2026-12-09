import { initializeApp } from "firebase/app";
import {
  type Auth,
  type AuthCredential,
  browserPopupRedirectResolver,
  EmailAuthProvider,
  GoogleAuthProvider,
  initializeAuth,
  inMemoryPersistence,
  isSignInWithEmailLink,
  linkWithCredential,
  linkWithPhoneNumber,
  linkWithPopup,
  PhoneAuthProvider,
  sendSignInLinkToEmail,
  signInWithCredential,
  signInWithPhoneNumber,
  unlink,
  updatePhoneNumber,
  verifyBeforeUpdateEmail,
  type User,
} from "firebase/auth";
import { firebaseErrorCode } from "./firebase-errors";
import {
  AuthError,
  type EmailLinkRequest,
  type PhoneCodeSent,
  type TakenError,
  type WayIn,
  type WaysInActions,
} from "./types";

/**
 * Phone codes and linking ways in (ADR 0068), loaded only when someone uses them. Every phone code goes through
 * reCAPTCHA Enterprise's SMS defense, which the project enforces: no verifier is passed, so a project without it refuses
 * rather than sending unchecked. Linking is the provider's own, so one account holds every way in.
 */

const PROVIDER: Record<WayIn, string> = { google: "google.com", email: "password", phone: "phone" };

/** The address a link to add it was sent to, so the same device needn't ask again. Not a credential. */
const LINK_KEY = "idleo.emailToLink";

function rememberLink(email: string | null): void {
  try {
    if (email === null) {
      localStorage.removeItem(LINK_KEY);
    } else {
      localStorage.setItem(LINK_KEY, email);
    }
  } catch {
    // Storage is blocked: the link can't be finished on this device, and the person is told to send another.
  }
}

function rememberedLink(): string | null {
  try {
    return localStorage.getItem(LINK_KEY);
  } catch {
    return null;
  }
}

const codeOf = (error: unknown): string =>
  typeof error === "object" && error && "code" in error ? String(error.code) : "";

export function firebaseWaysIn(auth: Auth): WaysInActions {
  let other: Auth | null = null;

  /** The other account's sign-in, made aside in an app of its own that keeps nothing, so this one stays signed in. */
  const otherAuth = (): Auth => {
    other ??= initializeAuth(initializeApp(auth.app.options, "idleo-other-account"), {
      persistence: inMemoryPersistence,
    });
    return other;
  };

  const user = (): User => {
    if (!auth.currentUser) {
      throw new AuthError("sign-in-again");
    }
    return auth.currentUser;
  };

  /** After a change, a new token at once, so the server sees it on the next call rather than within the hour. */
  const refresh = async (): Promise<void> => {
    await user().getIdToken(true);
  };

  /**
   * A way in that's already another account's, as the provider refused it: the credential it gave back proves the
   * other account (its ID token, for the server), then links here once that account is closed.
   */
  const taken = (error: unknown, way: WayIn): AuthError | TakenError | null => {
    const code = codeOf(error);
    if (code !== "auth/credential-already-in-use" && code !== "auth/email-already-in-use") {
      return null;
    }
    const credential: AuthCredential | null =
      way === "phone"
        ? PhoneAuthProvider.credentialFromError(error as never)
        : GoogleAuthProvider.credentialFromError(error as never);
    if (credential === null) {
      return new AuthError("taken", error);
    }
    const refused: TakenError = Object.assign(new AuthError("taken", error), {
      taken: {
        way,
        async proveOtherAccount() {
          try {
            return await (await signInWithCredential(otherAuth(), credential)).user.getIdToken();
          } catch (failure) {
            throw firebaseErrorCode(failure);
          }
        },
        async linkAfterMove() {
          try {
            await linkWithCredential(user(), credential);
          } catch (failure) {
            throw firebaseErrorCode(failure);
          }
          await refresh();
        },
      },
    });
    return refused;
  };

  /** Sends a code, and confirms it with what's done after. */
  const coded = async (
    way: WayIn | null,
    send: () => Promise<(code: string) => Promise<unknown>>,
  ): Promise<PhoneCodeSent> => {
    let confirm: (code: string) => Promise<unknown>;
    try {
      confirm = await send();
    } catch (error) {
      throw firebaseErrorCode(error);
    }
    return {
      async confirm(code: string) {
        try {
          await confirm(code);
        } catch (error) {
          throw (way && taken(error, way)) ?? firebaseErrorCode(error);
        }
      },
    };
  };

  return {
    sendPhoneCode(phoneNumber: string): Promise<PhoneCodeSent> {
      return coded(null, async () => {
        const result = await signInWithPhoneNumber(auth, phoneNumber);
        return (code) => result.confirm(code);
      });
    },

    async linkGoogle(loginHint: string | null): Promise<void> {
      const provider = new GoogleAuthProvider();
      if (loginHint !== null) {
        provider.setCustomParameters({ login_hint: loginHint });
      }
      try {
        await linkWithPopup(user(), provider, browserPopupRedirectResolver);
      } catch (error) {
        throw taken(error, "google") ?? firebaseErrorCode(error);
      }
      await refresh();
    },

    async linkEmail(email: string, returnUrl: string): Promise<EmailLinkRequest> {
      user();
      try {
        await sendSignInLinkToEmail(auth, email, { url: returnUrl, handleCodeInApp: true });
      } catch (error) {
        throw firebaseErrorCode(error);
      }
      rememberLink(email);
      return { kind: "sent" };
    },

    async completeLinkEmail(url: string): Promise<void> {
      const email = rememberedLink();
      if (email === null || !isSignInWithEmailLink(auth, url)) {
        throw new AuthError("not-a-link");
      }
      try {
        await linkWithCredential(user(), EmailAuthProvider.credentialWithLink(email, url));
      } catch (error) {
        const mapped = firebaseErrorCode(error);
        throw mapped.code === "invalid-email" ? new AuthError("wrong-email", error) : mapped;
      }
      rememberLink(null);
      await refresh();
    },

    linkPhone(phoneNumber: string): Promise<PhoneCodeSent> {
      return coded("phone", async () => {
        const result = await linkWithPhoneNumber(user(), phoneNumber);
        return async (code) => {
          await result.confirm(code);
          await refresh();
        };
      });
    },

    changePhone(phoneNumber: string): Promise<PhoneCodeSent> {
      return coded("phone", async () => {
        const verificationId = await new PhoneAuthProvider(auth).verifyPhoneNumber(phoneNumber);
        return async (code) => {
          await updatePhoneNumber(user(), PhoneAuthProvider.credential(verificationId, code));
          await refresh();
        };
      });
    },

    async changeEmail(email: string, returnUrl: string): Promise<void> {
      try {
        await verifyBeforeUpdateEmail(user(), email, { url: returnUrl, handleCodeInApp: false });
      } catch (error) {
        throw firebaseErrorCode(error);
      }
    },

    async unlink(way: WayIn): Promise<void> {
      try {
        await unlink(user(), PROVIDER[way]);
      } catch (error) {
        throw firebaseErrorCode(error);
      }
      await refresh();
    },
  };
}
