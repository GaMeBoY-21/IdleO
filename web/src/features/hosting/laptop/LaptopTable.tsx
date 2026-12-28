import { Link } from "wouter";
import { useEarnings, useTelemetry, type Host } from "@/api/hosting";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { RelativeTime } from "@/components/ui/Time";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { gigabytes, gpuName } from "@/lib/gpu";
import { machineState } from "@/lib/hosting";
import { formatMoney } from "@/lib/money";
import { laptopPath } from "@/sites/host/paths";
import { PauseSwitch } from "../PauseSwitch";

/** The GPU, its rating and its earnings give way below 1200 px, where the laptop's own screen says them. */
const WIDE = "hidden xl:table-cell";
const COLUMNS: readonly Column[] = [
  { label: "Laptop" },
  { label: "GPU", width: cn("w-48", WIDE) },
  { label: "Status", width: "w-1/4" },
  { label: "GPU now", width: "w-24 roomy" },
  { label: "Price an hour", numeric: true, width: "w-24" },
  { label: "Rating", numeric: true, width: cn("w-16", WIDE) },
  { label: "Earned in all", numeric: true, width: cn("w-24", WIDE) },
  { label: "Takes new sessions", width: "w-32", numeric: true },
];

/**
 * The laptop's Laptops tab (web/DESIGN.md "Lists"): one row a laptop, as a fleet is listed (Tailscale's machines,
 * Vercel's projects), so ten laptops fit on one screen. The name opens the laptop; the switch pauses it in place.
 */
export function LaptopTable({
  machines,
  enabled,
}: {
  machines: Host[];
  /** Whether the earnings may be asked for yet: after the screen's first paint. */
  enabled: boolean;
}) {
  const earnings = useEarnings(false, enabled);
  const earned = new Map(
    earnings.data?.pages[0]?.machines.map((machine) => [machine.hostId, machine.earnedPaise]),
  );
  return (
    <DataTable fixed caption="Your laptops" columns={COLUMNS}>
      {machines.map((host) => (
        <LaptopRow key={host.id} host={host} earned={earned.get(host.id)} />
      ))}
    </DataTable>
  );
}

/**
 * The table before the laptops arrive: its headings and two rows of the same height (most hosts have one or two), so
 * what's under it stays put when they come.
 */
export function LaptopTableSkeleton() {
  return (
    <div role="status" aria-label="Loading your laptops">
      <DataTable fixed caption="Your laptops" columns={COLUMNS}>
        {[0, 1].map((row) => (
          <DataRow key={row} aria-hidden="true">
            <DataCell>
              <SkeletonLine size="small" width="w-32" />
            </DataCell>
            <DataCell className={WIDE}>
              <SkeletonLine size="small" width="w-32" />
            </DataCell>
            <DataCell>
              <SkeletonLine size="small" width="w-24" />
            </DataCell>
            <DataCell className="roomy" />
            <DataCell />
            <DataCell className={WIDE} />
            <DataCell className={WIDE} />
            <DataCell>
              {/* The switch's height, which is the row's. */}
              <div className="min-h-control pointer-coarse:min-h-touch" />
            </DataCell>
          </DataRow>
        ))}
      </DataTable>
    </div>
  );
}

function LaptopRow({ host, earned }: { host: Host; earned: number | undefined }) {
  const now = useNow("half-minute");
  const state = machineState(host, now);
  const telemetry = useTelemetry(host.id, host.online);
  const gpu = host.gpus.find((candidate) => !candidate.gone);
  const reading = telemetry.data?.now?.gpus[0];
  return (
    <DataRow>
      <DataCell>
        <Link
          href={laptopPath(host.id)}
          data-state={state.kind}
          className="block truncate font-medium text-ink underline-offset-4 hover:underline"
          title={host.name}
        >
          {host.name}
        </Link>
      </DataCell>
      <DataCell className={cn(WIDE, "text-ink-subtle tabular")}>
        <span className="block truncate" title={gpu ? gpuName(gpu.model) : undefined}>
          {gpu ? `${gpuName(gpu.model)} · ${gigabytes(gpu.vramMb)}` : "Not reported yet"}
        </span>
      </DataCell>
      <DataCell>
        <span className="flex items-center gap-2">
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
          <span className="min-w-0">
            <span className="text-ink">{state.kind === "paused" ? state.detail : state.label}</span>
            <span className="text-ink-subtle tabular">
              {host.currentSession ? (
                <> · {formatMoney(host.currentSession.earnedSoFarPaise)} so far</>
              ) : state.kind === "paused" ? null : host.online && host.onlineSince ? (
                <>
                  {" "}
                  · since <RelativeTime value={host.onlineSince} />
                </>
              ) : host.lastSeenAt ? (
                <>
                  {" "}
                  · last seen <RelativeTime value={host.lastSeenAt} />
                </>
              ) : (
                " · never connected"
              )}
            </span>
          </span>
        </span>
      </DataCell>
      <DataCell className="roomy text-ink-subtle tabular">
        {reading ? `${reading.tempC}°C · ${reading.utilPct}%` : "—"}
      </DataCell>
      <DataCell numeric className="text-ink">
        {host.listing ? formatMoney(host.listing.pricePerHour) : "—"}
      </DataCell>
      <DataCell numeric className={cn(WIDE, "text-ink")}>
        {/* The rating comes with the laptop, from 5 ratings (ADR 0028); under that, a dash. */}
        {host.rating?.averageStars.toFixed(1) ?? "—"}
      </DataCell>
      <DataCell numeric className={cn(WIDE, "text-ink")}>
        {/* A new figure, not "—" rewritten: a right-aligned line that grows would move its start. */}
        {earned === undefined ? <span key="none">—</span> : <span key="earned">{formatMoney(earned)}</span>}
      </DataCell>
      <DataCell numeric>
        <PauseSwitch host={host} compact />
      </DataCell>
    </DataRow>
  );
}
