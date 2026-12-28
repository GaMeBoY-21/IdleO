import type { Session } from "@/api/queries";
import { Tile } from "@/components/ui/Tile";
import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { RelativeTime } from "@/components/ui/Time";
import { gigabytes, gpuName } from "@/lib/gpu";
import { CheckpointFacts, lastCheckpoint } from "../Checkpoints";
import type { LogSignals } from "@/lib/log-signals";

/**
 * The GPU and the numbers about the run, as a panel beside the log (approved reference `Session`): its model and memory,
 * and four figures in one strip: how busy and how hot the GPU is (from its host's heartbeats, "—" when they're
 * stale; §0.4 of the API), how many checkpoints are saved, and the step the job's log says it is at. Never the host's
 * identity: it says whose it is only as "someone's gaming laptop".
 */
export function StatsPanel({ session, signals }: { session: Session; signals: LogSignals }) {
  const gpu = session.gpu;
  const saved = session.checkpoints.length;
  const last = lastCheckpoint(session);
  return (
    <Tile as="section" aria-label="The GPU" className="flex shrink-0 flex-col gap-4">
      {gpu && (
        <div className="flex flex-wrap items-baseline justify-between gap-x-4">
          <h2 className="text-section">
            {gpuName(gpu.model)} · {gigabytes(gpu.vramMb)}
          </h2>
          <span className="text-small text-ink-subtle">someone&apos;s gaming laptop</span>
        </div>
      )}
      <StatGrid>
        {gpu && (
          <>
            <StatTile label="GPU busy">{gpu.utilPct == null ? "—" : `${gpu.utilPct}%`}</StatTile>
            <StatTile label="Temperature">{gpu.tempC == null ? "—" : `${gpu.tempC}°C`}</StatTile>
          </>
        )}
        <StatTile label="Checkpoints">{saved === 0 ? "None yet" : saved}</StatTile>
        <StatTile label="Step">{signals.step ? `${signals.step.at}/${signals.step.of}` : "—"}</StatTile>
      </StatGrid>
      {last && (
        <p className="text-small text-ink-subtle">
          Last checkpoint saved <RelativeTime value={last.completedAt} />
        </p>
      )}
      <CheckpointFacts session={session} />
      {gpu && (
        <p className="sr-only">
          {gpu.utilPct == null || gpu.tempC == null
            ? "Reading its use…"
            : `${gpu.utilPct}% busy · ${gpu.tempC}°C`}
        </p>
      )}
    </Tile>
  );
}
