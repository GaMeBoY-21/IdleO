import { cn } from "@/lib/cn";
import { usePause, useResume, type Host } from "@/api/hosting";
import { Switch } from "@/components/ui/Inputs";
import { problemMessage } from "@/lib/problems";

/**
 * Whether a laptop takes new sessions, switched on its card (web/DESIGN.md "Hosting"): off pauses it until it's switched
 * back on, on resumes it. A session it's running always finishes; the choice of how long a pause lasts is on the
 * laptop's own screen (PauseControl).
 */
export function PauseSwitch({
  host,
  className,
  compact = false,
}: {
  host: Host;
  className?: string;
  /** In a table row, where the column's heading says what it is: the switch alone, named for its laptop. */
  compact?: boolean;
}) {
  const pause = usePause(host.id);
  const resume = useResume(host.id);
  const busy = pause.isPending || resume.isPending;
  const error = pause.error ?? resume.error;
  return (
    <Switch
      label={compact ? "" : "Takes new sessions"}
      aria-label={`${host.name} takes new sessions`}
      bare={compact}
      checked={!host.paused}
      disabled={busy}
      aria-busy={busy || undefined}
      error={error ? problemMessage(error) : undefined}
      hint={host.currentSession && !compact ? "Its running session finishes first." : undefined}
      className={cn(compact && "items-end", className)}
      onChange={(event) => {
        if (event.target.checked) {
          resume.mutate();
        } else {
          pause.mutate(null);
        }
      }}
    />
  );
}
