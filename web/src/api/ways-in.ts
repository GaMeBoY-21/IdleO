import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { makePasskey, signWithPasskey } from "@/lib/webauthn";
import type { WayIn } from "@/auth";
import { api, data } from "./client";
import { ApiError } from "./errors";
import { keys } from "./queries";
import type { components } from "./schema.gen";

/**
 * Ways in and passkeys (ADR 0068): a code by email and the password's changes (ADR 0084), our own limit before the provider
 * texts a code, the permit a removal or change needs,
 * moving a way in off an empty account, and the person's passkeys for a quick fresh sign-in.
 */

const DEVICE_KEY = "idleo.device";

/** This browser's own random id, so a limit can count codes per device. Not a credential, and nothing else reads it. */
export function deviceId(): string {
  try {
    const kept = localStorage.getItem(DEVICE_KEY);
    if (kept !== null && /^[A-Za-z0-9-]{8,64}$/.test(kept)) {
      return kept;
    }
    const made = crypto.randomUUID();
    localStorage.setItem(DEVICE_KEY, made);
    return made;
  } catch {
    // Storage is blocked: a new id each time, which the limits per number and address still hold.
    return crypto.randomUUID();
  }
}

async function noContent(call: Promise<{ response: Response; error?: unknown }>): Promise<void> {
  const { response, error } = await call;
  if (!response.ok) {
    throw ApiError.of(response.status, error);
  }
}

/** Asks our own limits whether a code may be sent to this number now (204), before the provider sends it. */
export function askForPhoneCode(phoneNumber: string): Promise<void> {
  return noContent(api.POST("/v1/public/phone-codes", { body: { phoneNumber, device: deviceId() } }));
}

/** A code was sent to an email (ADR 0084): the try it's for. */
export type EmailCodeAsked = components["schemas"]["EmailCodeSent"];

/** Sends a 6-digit code to the email; the same answer whether or not it has an account. */
export function askForEmailCode(email: string): Promise<EmailCodeAsked> {
  return data(api.POST("/v1/public/email-codes", { body: { email, device: deviceId() } }));
}

/** What the right code gives, once: the provider's own code, to finish signing in or adding the email with. */
export async function confirmEmailCode(asked: EmailCodeAsked, code: string): Promise<string> {
  const { linkCode } = await data(
    api.POST("/v1/public/email-codes/{id}/confirm", { params: { path: { id: asked.id } }, body: { code } }),
  );
  return linkCode;
}

/** Says a password was just set at the provider, never the password: every other sign-in ends, and the person is told. */
export function passwordChosen(): Promise<void> {
  return noContent(api.PUT("/v1/me/password"));
}

/** Takes the account's password off, here and at the provider. */
export function removePassword(): Promise<void> {
  return noContent(api.DELETE("/v1/me/password"));
}

/** Asks leave to remove or change a way in: given only after a fresh sign-in, it's used by the next token. */
export function askPermit(way: WayIn, action: "remove" | "change"): Promise<void> {
  return noContent(api.POST("/v1/me/ways-in/{way}/permits", { params: { path: { way } }, body: { action } }));
}

/** Closes the other, empty account the person just proved, so its way in can come here. */
export function moveAccount(otherSignIn: string): Promise<void> {
  return noContent(api.POST("/v1/me/account-moves", { body: { otherSignIn } }));
}

export const passkeyKeys = { list: ["passkeys"] as const };

export function usePasskeys(enabled = true) {
  return useQuery({
    queryKey: passkeyKeys.list,
    enabled,
    queryFn: () => data(api.GET("/v1/me/passkeys")),
  });
}

/** Makes a passkey on this device for the account (it needs a fresh sign-in). */
export function useAddPasskey() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async (name: string) => {
      const options = await data(api.POST("/v1/me/passkeys/registrations"));
      return data(api.POST("/v1/me/passkeys", { body: await makePasskey(options, name) }));
    },
    onSuccess: () => void client.invalidateQueries({ queryKey: passkeyKeys.list }),
  });
}

export function useRemovePasskey() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => noContent(api.DELETE("/v1/me/passkeys/{id}", { params: { path: { id } } })),
    onSuccess: () => void client.invalidateQueries({ queryKey: passkeyKeys.list }),
  });
}

/** Proves it's the person with a passkey: this sign-in counts as fresh for ten minutes (ADR 0068). */
export async function proveWithPasskey(): Promise<void> {
  const options = await data(api.POST("/v1/me/passkeys/assertions"));
  await noContent(api.POST("/v1/me/passkeys/proofs", { body: await signWithPasskey(options) }));
}

/** After a way in changes, the account as the server now has it. */
export function useRefreshMe() {
  const client = useQueryClient();
  return () => client.invalidateQueries({ queryKey: keys.me });
}
