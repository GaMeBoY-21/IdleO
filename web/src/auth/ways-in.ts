import { authStore } from "./index";

// Apart from index.ts, so the main script doesn't carry what only phone sign-in and Account's ways in use (ADR 0049).
import type { PhoneCodeSent, WayIn } from "./types";

const actions = async () => (await authStore.adapterNow()).waysIn();

/**
 * Signing in with a phone code, and adding, changing and removing ways in (ADR 0068), the provider's own linking, so one
 * account holds them all. The server learns of each from the next token, and asks for a permit first for a removal or
 * change.
 */
export const waysIn = {
  /** Texts a code to sign in with (ADR 0068): the caller has asked our own limits first (`/v1/public/phone-codes`). */
  async signInWithPhone(phoneNumber: string): Promise<PhoneCodeSent> {
    return (await (await authStore.adapterNow()).phone()).sendPhoneCode(phoneNumber);
  },
  async addGoogle(loginHint: string | null = null): Promise<void> {
    await (await actions()).linkGoogle(loginHint);
  },
  /** `linkCode`: what our API gave for the code sent to the new address (ADR 0084). */
  async addEmail(email: string, linkCode: string): Promise<void> {
    await (await actions()).linkEmail(email, linkCode);
  },
  /** Makes this sign-in fresh with a code sent to the account's own email. */
  async confirmEmail(email: string, linkCode: string): Promise<void> {
    await (await actions()).confirmEmail(email, linkCode);
  },
  async passwordRemoved(): Promise<void> {
    await (await actions()).passwordRemoved();
  },
  async addPhone(phoneNumber: string): Promise<PhoneCodeSent> {
    return (await actions()).linkPhone(phoneNumber);
  },
  async changePhone(phoneNumber: string): Promise<PhoneCodeSent> {
    return (await actions()).changePhone(phoneNumber);
  },
  async changeEmail(email: string): Promise<void> {
    await (await actions()).changeEmail(email, `${window.location.origin}/account/`);
  },
  async remove(way: WayIn): Promise<void> {
    await (await actions()).unlink(way);
  },
};
