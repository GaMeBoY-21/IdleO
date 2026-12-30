import { useLocation } from "wouter";
import { ApiError } from "@/api/errors";
import { signOut } from "@/auth";
import { Button } from "@/components/ui/Button";
import { ConfirmWithPasskey } from "@/features/account/ConfirmWithPasskey";

/** Whether a change was refused because the sign-in is too old for it. */
export function needsFreshSignIn(error: unknown): boolean {
  return error instanceof ApiError && error.type === "/problems/fresh-sign-in-required";
}

/** The two ways to a fresh sign-in: a passkey on this device, or signing in again and coming back to this page. */
export function SignInAgain({ onConfirmed }: { onConfirmed: () => void }) {
  const [, navigate] = useLocation();
  return (
    <div className="flex flex-col gap-2">
      <ConfirmWithPasskey onConfirmed={onConfirmed} />
      <Button
        variant="ghost"
        className="self-start"
        onClick={() => {
          // With its query: a laptop's page names the laptop there.
          const back = `${window.location.pathname}${window.location.search}`;
          void signOut().then(() => navigate(`/sign-in/?next=${encodeURIComponent(back)}`));
        }}
      >
        Sign in again
      </Button>
    </div>
  );
}
