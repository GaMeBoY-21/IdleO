import { useState } from "react";
import { proveWithPasskey } from "@/api/ways-in";
import { Button } from "@/components/ui/Button";
import { problemMessage } from "@/lib/problems";
import { passkeysAvailable } from "@/lib/webauthn";

/**
 * Beside "Sign in again" where a fresh sign-in is asked for: a passkey on this device proves it's the person, and the
 * sign-in counts as fresh for ten minutes (ADR 0068). Then the action is tried again.
 */
export function ConfirmWithPasskey({ onConfirmed }: { onConfirmed: () => void }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (!passkeysAvailable()) {
    return null;
  }
  return (
    <>
      <Button
        variant="ghost"
        className="self-start"
        busy={busy}
        onClick={() => {
          setError(null);
          setBusy(true);
          proveWithPasskey()
            .then(onConfirmed)
            .catch((failure: unknown) =>
              setError(
                failure instanceof DOMException
                  ? "No passkey was used. Try again, or sign in again instead."
                  : problemMessage(failure),
              ),
            )
            .finally(() => setBusy(false));
        }}
      >
        Confirm with a passkey
      </Button>
      {error && <p className="text-small text-danger">{error}</p>}
    </>
  );
}
