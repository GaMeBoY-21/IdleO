import { Star } from "lucide-react";
import { Link } from "wouter";
import { useEarnings, useTelemetry, type Host } from "@/api/hosting";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { RelativeTime } from "@/components/ui/Time";
import { Tile } from "@/components/ui/Tile";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { gigabytes, gpuName } from "@/lib/gpu";
import { machineState } from "@/lib/hosting";
import { formatMoney } from "@/lib/money";
import { laptopPath } from "@/sites/host/paths";
import { PauseSwitch } from "../PauseSwitch";

const COLUMNS: readonly Column[] = [
  { label: "Laptop" },
  { label: "Status", width: "w-56" },
  { label: "GPU now", width: "w-36", wide: true },
  { label: "Price an hour", numeric: true, width: "w-32" },
  { label: "Rating", numeric: true, width: "w-24", wide: true },
  { label: "Earned in all", numeric: true, width: "w-32", wide: true },
  { label: "Takes new sessions", width: "w-40", numeric: true },
];

/**
 * The laptop's Laptops tab (web/DESIGN.md "Tables"): one row a laptop, as a fleet is listed (Tailscale's machines,
 * Vercel's projects), so ten laptops fit on one screen. The name opens the laptop; the switch pauses it in place.
 */
export function LaptopTable({
  machines,
  enabled,
  className,
}: {
  machines: Host[];
  /** Whether the earnings may be asked for yet: after the screen's first paint. */
  enabled: boolean;
  className?: string;
}) {
  const earnings = useEarnings(false, enabled);
  const earned = new Map(
    earnings.data?.pages[0]?.machines.map((machine) => [machine.hostId, machine.earnedPaise]),
  );
  return (
    <Tile className={cn("px-6 py-2", className)}>
      <DataTable caption="Your laptops" columns={COLUMNS}>
        {machines.map((host) => (
          <LaptopRow key={host.id} host={host} earned={earned.get(host.id)} />
        ))}
      </DataTable>
    </Tile>
  );
}

/**
 * The table before the laptops arrive: its headings and two rows of the same height (most hosts have one or two), so
 * the cards under it stay put when they come.
 */
export function LaptopTableSkeleton({ className }: { className?: string }) {
  return (
    <Tile className={cn("px-6 py-2", className)}>
      <span role="status" aria-label="Loading your laptops" className="sr-only" />
      <DataTable caption="Your laptops" columns={COLUMNS}>
        {[0, 1].map((row) => (
          <DataRow key={row} className="h-16" aria-hidden="true">
            <DataCell>
              <span className="flex flex-col gap-1">
                <SkeletonLine size="body" width="w-32" />
                <SkeletonLine size="caption" width="w-40" />
              </span>
            </DataCell>
            <DataCell>
              <SkeletonLine size="small" width="w-24" />
            </DataCell>
            <DataCell className="hidden md:table-cell" />
            <DataCell numeric />
            <DataCell numeric className="hidden md:table-cell" />
            <DataCell numeric className="hidden md:table-cell" />
            <DataCell numeric />
          </DataRow>
        ))}
      </DataTable>
    </Tile>
  );
}

function LaptopRow({ host, earned }: { host: Host; earned: number | undefined }) {
  const now = useNow("half-minute");
  const state = machineState(host, now);
  const telemetry = useTelemetry(host.id, host.online);
  const gpu = host.gpus.find((candidate) => !candidate.gone);
  const reading = telemetry.data?.now?.gpus[0];
  return (
    <DataRow className="h-16">
      <DataCell>
        <Link
          href={laptopPath(host.id)}
          data-state={state.kind}
          className="flex flex-col gap-1 hover:underline"
        >
          <span className="text-body font-medium break-words text-ink">{host.name}</span>
          <span className="text-caption text-ink-subtle tabular">
            {gpu ? `${gpuName(gpu.model)} · ${gigabytes(gpu.vramMb)}` : "No GPU reported yet"}
          </span>
        </Link>
      </DataCell>
      <DataCell>
        <span className="flex flex-col gap-1">
          <span className="flex items-center gap-2 font-medium text-ink">
            <span
              aria-hidden="true"
              className={cn(
                "size-2 shrink-0 rounded-full",
                state.kind === "running"
                  ? "bg-live motion-safe:animate-pulse"
                  : state.active
                    ? "bg-live"
                    : "bg-control",
              )}
            />
            {state.kind === "paused" ? state.detail : state.label}
          </span>
          <span className="text-caption text-ink-subtle">
            {host.currentSession ? (
              `Earning ${formatMoney(host.currentSession.earnedSoFarPaise)} so far`
            ) : host.online && host.onlineSince ? (
              <>
                Online for <RelativeTime value={host.onlineSince} />
              </>
            ) : host.lastSeenAt ? (
              <>
                Last seen <RelativeTime value={host.lastSeenAt} />
              </>
            ) : (
              "Never connected"
            )}
          </span>
        </span>
      </DataCell>
      <DataCell className="hidden text-ink-subtle tabular md:table-cell">
        {reading ? `${reading.tempC}°C · ${reading.utilPct}%` : "—"}
      </DataCell>
      <DataCell numeric className="text-ink">
        {host.listing ? formatMoney(host.listing.pricePerHour) : "—"}
      </DataCell>
      <DataCell numeric className="hidden text-ink tabular md:table-cell">
        {/* The rating comes with the laptop, from 5 ratings (ADR 0028); under that, a dash. */}
        {host.rating ? (
          <span className="inline-flex items-center gap-1">
            <Star
              aria-hidden="true"
              className="size-3.5 text-warning"
              fill="currentColor"
              strokeWidth={1.75}
            />
            <span className="sr-only">Rated </span>
            {host.rating.averageStars.toFixed(1)}
            <span className="sr-only"> out of 5</span>
          </span>
        ) : (
          "—"
        )}
      </DataCell>
      <DataCell numeric className="hidden text-ink md:table-cell">
        {/* A new figure, not "—" rewritten: a right-aligned line that grows would move its start. */}
        {earned === undefined ? <span key="none">—</span> : <span key="earned">{formatMoney(earned)}</span>}
      </DataCell>
      <DataCell numeric>
        <PauseSwitch host={host} compact />
      </DataCell>
    </DataRow>
  );
}
