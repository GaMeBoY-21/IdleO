import { AuthError } from "./types";

/** Firebase Auth's error codes, as the app's own (ADR 0018). */
export function firebaseErrorCode(error: unknown): AuthError {
  const code = typeof error === "object" && error && "code" in error ? String(error.code) : "";
  switch (code) {
    case "auth/popup-blocked":
      return new AuthError("popup-blocked", error);
    case "auth/popup-closed-by-user":
    case "auth/cancelled-popup-request":
    case "auth/user-cancelled":
      return new AuthError("popup-closed", error);
    case "auth/expired-action-code":
      return new AuthError("link-expired", error);
    case "auth/invalid-action-code":
      return new AuthError("link-used", error);
    case "auth/invalid-email":
      return new AuthError("invalid-email", error);
    case "auth/network-request-failed":
      return new AuthError("network", error);
    case "auth/invalid-verification-code":
      return new AuthError("wrong-code", error);
    case "auth/code-expired":
    case "auth/missing-verification-code":
      return new AuthError("code-expired", error);
    case "auth/too-many-requests":
      return new AuthError("too-many-tries", error);
    case "auth/invalid-phone-number":
    case "auth/missing-phone-number":
      return new AuthError("invalid-phone", error);
    // The SMS region policy (ADR 0068): the provider sends to open countries only.
    case "auth/operation-not-allowed":
    case "auth/unsupported-first-factor":
      return new AuthError("region-not-open", error);
    case "auth/quota-exceeded":
      return new AuthError("codes-paused", error);
    case "auth/captcha-check-failed":
    case "auth/invalid-app-credential":
    case "auth/missing-app-credential":
    case "auth/recaptcha-not-enabled":
      return new AuthError("robot-check", error);
    case "auth/provider-already-linked":
      return new AuthError("already-linked", error);
    case "auth/credential-already-in-use":
    case "auth/email-already-in-use":
    case "auth/account-exists-with-different-credential":
      return new AuthError("taken", error);
    case "auth/weak-password":
    case "auth/password-does-not-meet-requirements":
      return new AuthError("weak-password", error);
    case "auth/requires-recent-login":
    case "auth/user-token-expired":
      return new AuthError("sign-in-again", error);
    default:
      return new AuthError("unknown", error);
  }
}
