import { type Auth, signInWithPhoneNumber } from "firebase/auth";
import { firebaseErrorCode } from "./firebase-errors";
import type { PhoneCodeSent, PhoneSignIn } from "./types";

/**
 * Signing in with a code by SMS (ADR 0068), loaded only when someone picks it, apart from linking (firebase-ways-in.ts),
 * which a site without Account's ways in never loads. Every code goes through reCAPTCHA Enterprise's SMS defense, which
 * the project enforces: no verifier is passed, so a project without it refuses rather than sending unchecked.
 */
export function firebasePhone(auth: Auth): PhoneSignIn {
  return {
    async sendPhoneCode(phoneNumber: string): Promise<PhoneCodeSent> {
      let result: Awaited<ReturnType<typeof signInWithPhoneNumber>>;
      try {
        result = await signInWithPhoneNumber(auth, phoneNumber);
      } catch (error) {
        throw firebaseErrorCode(error);
      }
      return {
        async confirm(code: string) {
          try {
            await result.confirm(code);
          } catch (error) {
            throw firebaseErrorCode(error);
          }
        },
      };
    },
  };
}
