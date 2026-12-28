import type { ReactNode } from "react";
import { ConfirmDialog } from "@/components/ui/Sheet";

/**
 * Stopping a running session: the one dialog the app has (web/DESIGN.md principle 5), because it ends something the
 * renter may not be able to start again where it was.
 */
export function StopDialog({
  open,
  onOpenChange,
  onStop,
  stopping,
  error,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onStop: () => void;
  stopping: boolean;
  error: ReactNode;
}) {
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title="Stop this session?"
      description="Charging ends when it stops. The job gets about a minute to finish up. Then what's in its outputs folder is saved, if there's time, and some of it may be unfinished."
      keep="Keep it running"
      confirm="Stop the session"
      onConfirm={onStop}
      busy={stopping}
      error={error}
    />
  );
}
