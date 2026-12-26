import { COMMON } from "./common-passwords";

/** The least Firebase accepts too: its password policy is set to the same (docs/runbooks/identity-provider-setup.md). */
export const SHORTEST = 10;

/**
 * What's wrong with a new password, or undefined (ADR 0084): too short, the person's own email or username, or one of the
 * most common. No rule about symbols: length is what makes one hard to guess. Judged here only, since a password never
 * reaches our API.
 */
export function passwordProblem(
  password: string,
  { email, username }: { email: string; username: string | null },
): string | undefined {
  if (password.length < SHORTEST) {
    return `Use at least ${SHORTEST} characters.`;
  }
  const plain = password.trim().toLowerCase();
  const address = email.toLowerCase();
  const own = [address, address.split("@")[0], username?.toLowerCase()];
  if (own.includes(plain.replace(/^@/, "")) || plain.includes(address)) {
    return "Don't use your own email or username.";
  }
  if (COMMON.has(plain) || new Set(plain).size < 4) {
    return "That's one of the most common passwords. Choose another.";
  }
  return undefined;
}
