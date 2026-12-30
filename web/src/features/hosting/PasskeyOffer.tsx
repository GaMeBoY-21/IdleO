import { Link } from "wouter";
import { usePasskeys } from "@/api/ways-in";
import { SettingsSection } from "@/features/account/SettingsSection";
import { passkeysAvailable } from "@/lib/webauthn";

/**
 * Offered on Payout details to someone with no passkey yet, so it's there before the first payout: the quickest way to
 * the fresh sign-in that changing a UPI ID or a price asks for (ADR 0068), and one that can't be phished. Drawn only
 * once we know there's none, at the end of the page, so nothing above it moves.
 */
export function PasskeyOffer({ enabled }: { enabled: boolean }) {
  const passkeys = usePasskeys(enabled && passkeysAvailable());
  if (passkeys.data?.passkeys.length !== 0) {
    return null;
  }
  return (
    <SettingsSection
      id="passkey-offer-title"
      title="Add a passkey"
      description="Before your first payout."
      rows={false}
    >
      <p className="text-small text-ink" data-testid="passkey-offer">
        With a fingerprint, face or PIN on this device, proving it&apos;s you when you change where money goes
        takes one touch, and it can&apos;t be phished.
      </p>
      <Link href="/account/security/" className="self-start text-small underline">
        Add one in Sign-in &amp; security
      </Link>
    </SettingsSection>
  );
}
