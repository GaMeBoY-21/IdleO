import type { ReactNode } from "react";
import { ConfirmDialog } from "@/components/ui/Sheet";

/**
 * Signing out everywhere (ADR 0062): a sheet that says what ends and what doesn't, never a browser dialog. For a lost
 * phone or laptop, or a sign-in that wasn't the person's.
 */
export function SignOutEverywhereDialog({
  open,
  onOpenChange,
  onConfirm,
  busy,
  error,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onConfirm: () => void;
  busy: boolean;
  error: ReactNode;
}) {
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title="Sign out everywhere?"
      description="Every browser and phone signed in as you is signed out at once, this one too, and has to sign in again. Your API keys keep working: revoke any you don't know on API keys."
      keep="Stay signed in"
      confirm="Sign out everywhere"
      onConfirm={onConfirm}
      busy={busy}
      error={error}
    />
  );
}
