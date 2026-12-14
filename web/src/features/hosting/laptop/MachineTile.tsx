import { formatMoney } from "@/lib/money";
import { Link } from "wouter";
import { useTelemetry, type Host } from "@/api/hosting";
import { Money } from "@/components/ui/Money";
import { Tile } from "@/components/ui/Tile";
import { Elapsed, RelativeTime } from "@/components/ui/Time";
import { useNow } from "@/lib/clock";
import { gigabytes, gpuName } from "@/lib/gpu";
import { machineState } from "@/lib/hosting";
import { cn } from "@/lib/cn";
import { laptopPath } from "@/sites/host/paths";
import { PauseSwitch } from "../PauseSwitch";

/**
 * One machine on a laptop's Hosting tab (web/DESIGN.md "Laptop layout"), a card: its state, with a dot,
 * and its temperature and use when it is online; its name, its GPU, memory and price an hour; and, at the foot,
 * what it is earning now, or the pause with a "Resume" pill. The top is the link into the machine. What it earns is
 * the server's, read again while it runs a session.
 */
export function MachineTile({ host, className }: { host: Host; className?: string }) {
  const now = useNow("half-minute");
  const state = machineState(host, now);
  const telemetry = useTelemetry(host.id, host.online);
  const gpu = host.gpus.find((candidate) => !candidate.gone);
  const reading = telemetry.data?.now?.gpus[0];
  const label = state.kind === "paused" ? state.detail : state.label;
  return (
    <Tile size="lg" className={cn("flex min-h-0 flex-col justify-between gap-4 xl:p-6", className)}>
      <Link
        href={laptopPath(host.id)}
        data-state={state.kind}
        className="flex flex-1 flex-col gap-4 hover:underline"
      >
        <span className="flex items-center justify-between gap-2 text-caption">
          <span
            className={cn(
              "flex items-center gap-2 font-semibold",
              state.kind === "running" ? "text-live" : "text-ink-subtle",
            )}
          >
            <span
              aria-hidden="true"
              className={cn(
                "size-2 rounded-full",
                state.kind === "running"
                  ? "bg-live motion-safe:animate-pulse"
                  : state.active
                    ? "bg-live"
                    : "bg-control",
              )}
            />
            {label}
          </span>
          {/* As wide as its longest reading, so a reading arriving moves nothing. */}
          <span className="w-28 shrink-0 text-start text-ink-subtle tabular">
            {reading
              ? `${reading.tempC}°C · ${reading.utilPct}% busy`
              : host.online
                ? "online"
                : host.presence === "UNKNOWN"
                  ? "checking…"
                  : "offline"}
          </span>
        </span>
        <span className="flex flex-col gap-1">
          <span className="text-section break-words text-ink">{host.name}</span>
          <span className="text-small text-ink-subtle tabular">
            {gpu ? `${gpuName(gpu.model)} · ${gigabytes(gpu.vramMb)}` : "No GPU reported yet"}
            {host.listing && ` · ${formatMoney(host.listing.pricePerHour)}`}
          </span>
        </span>
        <span className="flex flex-col gap-2">
          <span className="flex flex-col gap-1 text-small text-ink-subtle">
            {host.currentSession && (
              <span>
                {host.currentSession.runningLabel} · <Elapsed from={host.currentSession.startedAt} />
              </span>
            )}
            {host.online && host.onlineSince ? (
              <span>
                Online since <RelativeTime value={host.onlineSince} />
              </span>
            ) : host.lastSeenAt ? (
              <span>
                Last seen <RelativeTime value={host.lastSeenAt} />
              </span>
            ) : null}
            <span>
              {host.rating
                ? `${host.rating.averageStars.toFixed(1)} from ${host.rating.countAtLeast}+ ratings`
                : "Ratings appear after 5 sessions."}
            </span>
          </span>
        </span>
      </Link>
      {host.currentSession ? (
        <span className="flex items-baseline justify-between text-ink-subtle">
          <span className="text-caption">Earning now</span>
          <Money paise={host.currentSession.earnedSoFarPaise} className="text-title text-ink" />
        </span>
      ) : (
        <span className="text-caption text-ink-subtle">
          {host.paused ? "No new sessions while paused" : state.detail}
        </span>
      )}
      <PauseSwitch host={host} />
    </Tile>
  );
}
