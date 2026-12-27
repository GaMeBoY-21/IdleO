import { PauseSwitch } from "./PauseSwitch";
import { Skeleton } from "@/components/ui/Skeleton";
import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
import type { Host } from "@/api/hosting";
import { cn } from "@/lib/cn";
import { useNow } from "@/lib/clock";
import { machineState } from "@/lib/hosting";
import { laptopPath } from "@/sites/host/paths";

/**
 * One machine on the Hosting tab (docs/design/hosting/hosting-phone.html): its name, and its state in words. One that's
 * running a session is black and its dot pulses, as Home's bar is; the others are grey. The whole row opens it.
 */
export function MachineRow({ host }: { host: Host }) {
  const now = useNow("half-minute");
  const state = machineState(host, now);
  const running = state.kind === "running";
  return (
    <Link
      href={laptopPath(host.id)}
      data-state={state.kind}
      className={cn("flex min-h-14 items-center gap-4 p-4", running && "bg-surface-2")}
    >
      <span
        aria-hidden="true"
        className={cn(
          "size-3 shrink-0 rounded-full",
          running
            ? "bg-live ring-4 ring-live/25 motion-safe:animate-pulse"
            : state.active
              ? "bg-live"
              : "bg-control",
        )}
      />
      <span className="flex min-w-0 flex-1 flex-col gap-1">
        <span className="text-body font-semibold break-words">{host.name}</span>
        <span className={cn("text-caption tabular", "text-ink-subtle")}>{state.detail}</span>
      </span>
      <ChevronRight aria-hidden="true" className="size-5 shrink-0" strokeWidth={2} />
    </Link>
  );
}

/** The laptops on a phone: each a card of two parts, what it's doing (which opens it) and whether it takes new sessions. */
export function MachineCards({ hosts }: { hosts: Host[] }) {
  return (
    <ul className="flex flex-col gap-2">
      {hosts.map((host) => (
        <li key={host.id} className="stack">
          <MachineRow host={host} />
          <PauseSwitch host={host} className="px-4 py-1" />
        </li>
      ))}
    </ul>
  );
}

/** Two laptops' cards, before they arrive. */
export function MachineCardsSkeleton() {
  return (
    <div role="status" aria-label="Loading your laptops" className="flex flex-col gap-2">
      <Skeleton tile className="h-32 w-full" />
      <Skeleton tile className="h-32 w-full" />
    </div>
  );
}
