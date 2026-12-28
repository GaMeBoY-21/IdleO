/** Sign-in, whatever provider is behind it (ADR 0018): the app sees only these types. */

export interface AuthUser {
  uid: string;
  email: string | null;
}

export type SignedOutReason = "signed-out" | "expired";

export type AuthState =
  /** `uid`: whose sign-in is saved here, where the provider hasn't checked it yet: enough to draw their screen by. */
  | { status: "loading"; uid?: string }
  | { status: "signed-out"; reason: SignedOutReason | null }
  | { status: "signed-in"; user: AuthUser };

export type AuthErrorCode =
  | "popup-blocked"
  | "popup-closed"
  | "link-expired"
  | "link-used"
  | "not-a-link"
  | "wrong-email"
  | "invalid-email"
  | "network"
  | "wrong-code"
  | "code-expired"
  | "too-many-tries"
  | "invalid-phone"
  | "region-not-open"
  | "codes-paused"
  | "robot-check"
  | "already-linked"
  | "taken"
  | "sign-in-again"
  | "wrong-password"
  | "weak-password"
  | "unavailable-locally"
  | "unknown";

export class AuthError extends Error {
  readonly code: AuthErrorCode;

  constructor(code: AuthErrorCode, cause?: unknown) {
    super(code, { cause });
    this.name = "AuthError";
    this.code = code;
  }
}

/** What finishing a sign-in from a returned URL (an email link, or a redirect) did. */
export type CompletedSignIn = { kind: "signed-in" } | { kind: "needs-email" };

/** A way to sign in, as `GET /v1/me` lists them (ADR 0068). */
export type WayIn = "google" | "email" | "phone";

/** A code was texted: the person types it, and confirming signs in (or links). */
export interface PhoneCodeSent {
  confirm(code: string): Promise<void>;
}

/**
 * A way in that's already another IdleO account's (`taken`): signing in to that account with it, aside, without
 * leaving this one, gives that account's ID token, which proves it's the person's (ADR 0068). Then, once the other
 * account is closed, the same proof links it here.
 */
export interface TakenWayIn {
  way: WayIn;
  proveOtherAccount(): Promise<string>;
  linkAfterMove(): Promise<void>;
}

/** A `taken` refusal with its proof, when the provider gave one back (only the ways-in module makes these). */
export type TakenError = AuthError & { readonly taken: TakenWayIn };

/** Signing in by email (ADR 0084), at the provider: with the code we sent, or with a password. */
export interface EmailSignIn {
  /** Finishes with what our API gave for the right code (`/v1/public/email-codes/{id}/confirm`), once. */
  withCode(email: string, linkCode: string): Promise<void>;
  /** `wrong-password` for a wrong password, an unknown email and an account that never proved its email alike. */
  withPassword(email: string, password: string): Promise<void>;
  /** Sets the signed-in account's password, or a new one; `sign-in-again` when the sign-in is minutes old. */
  setPassword(password: string): Promise<void>;
}

/** What the provider does to text a sign-in code, and to add, change or remove a way in (ADR 0068). */
export interface PhoneSignIn {
  /** Texts a code to an E.164 number (ADR 0068); our own limits were asked first. */
  sendPhoneCode(phoneNumber: string): Promise<PhoneCodeSent>;
}

export interface WaysInActions {
  /** Links another way in to the signed-in account; `taken` comes back as a TakenError when the provider proves it. */
  linkGoogle(loginHint: string | null): Promise<void>;
  /** Adds an email with what our API gave for the code sent to it (ADR 0084). */
  linkEmail(email: string, linkCode: string): Promise<void>;
  /** Makes this sign-in fresh again with a code sent to the account's own email, without leaving the page. */
  confirmEmail(email: string, linkCode: string): Promise<void>;
  /** After our API took the password off: the sign-in here catches up. */
  passwordRemoved(): Promise<void>;
  linkPhone(phoneNumber: string): Promise<PhoneCodeSent>;
  /** A new number in place of the old one. */
  changePhone(phoneNumber: string): Promise<PhoneCodeSent>;
  /** A new email address in place of the old one, once its link is opened. */
  changeEmail(email: string, returnUrl: string): Promise<void>;
  unlink(way: WayIn): Promise<void>;
}

/**
 * One provider's sign-in. Exactly one implementation is in a build: Firebase in staging and production, the OIDC
 * mock against the local sign-in server for local runs and the end-to-end test.
 */
export interface AuthAdapter {
  /** Watches the signed-in user; returns the way to stop. Reports the current state at once. */
  watch(onChange: (state: AuthState) => void): () => void;
  signInWithGoogle(): Promise<void>;
  /** Signing in by email with a code or a password (ADR 0084), loaded only when first used. */
  email(): Promise<EmailSignIn>;
  /** Finishes a sign-in from the URL the provider sent the person back to; `email` when they've just typed it. */
  completeSignIn(url: string, email: string | null): Promise<CompletedSignIn>;
  /** Whether this URL is one the provider sent back to finish signing in. */
  isSignInReturn(url: string): boolean;
  /** Phone sign-in (ADR 0068), loaded only when first used; refused on the admin site, which never offers it. */
  phone(): Promise<PhoneSignIn>;
  /**
   * Adding, changing and removing ways in (ADR 0068), loaded only when first used; refused on a site without Account's
   * ways in (only the renter app has them: the host's and the admin's first loads haven't room).
   */
  waysIn(): Promise<WaysInActions>;
  /** The current ID token, refreshed first when `forceRefresh` or when it's about to expire; null if signed out. */
  getIdToken(forceRefresh: boolean): Promise<string | null>;
  signOut(): Promise<void>;
}
