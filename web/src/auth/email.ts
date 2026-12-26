import { authStore } from "./index";

// Apart from index.ts, so the main script doesn't carry what only the sign-in and password screens use (ADR 0049).
const actions = async () => (await authStore.adapterNow()).email();

/** Signing in by email, with a code our API sent or with a password (ADR 0084). */
export const emailSignIn = {
  /** `linkCode`: what our API gave for the right code. */
  async withCode(email: string, linkCode: string): Promise<void> {
    await (await actions()).withCode(email, linkCode);
  },
  async withPassword(email: string, password: string): Promise<void> {
    await (await actions()).withPassword(email, password);
  },
  /** The password goes to the provider alone; our API is told only that there is one (`passwordChosen`). */
  async setPassword(password: string): Promise<void> {
    await (await actions()).setPassword(password);
  },
};
