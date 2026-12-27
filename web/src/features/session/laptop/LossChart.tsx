import { Tile } from "@/components/ui/Tile";

/** The most points the line is drawn through: past this, more are finer than a pixel. */
const POINTS = 240;

/**
 * The losses as points of the line, 0 to 100 across and down: the highest loss at the top, the lowest at the foot. A long
 * run keeps `POINTS` of them, each the latest value of its share.
 */
export function lossLine(values: number[]): { x: number; y: number }[] {
  const count = Math.min(POINTS, values.length);
  const picked = Array.from(
    { length: count },
    (_, i) => values[Math.floor(((i + 1) * values.length) / count) - 1]!,
  );
  const low = Math.min(...picked);
  const span = Math.max(...picked) - low || 1;
  return picked.map((value, i) => ({ x: (i * 100) / (count - 1), y: 100 - ((value - low) * 100) / span }));
}

/**
 * "Training loss" (approved reference `Session`): the loss values the job's own log lines print, as one line
 * with the latest marked in the live colour, and the first and the latest values in the corner. Drawn only when the
 * log carries loss values: a job that prints none gets no chart, and nothing is made up.
 */
export function LossChart({ losses }: { losses: number[] }) {
  if (losses.length < 2) {
    return null;
  }
  const line = lossLine(losses);
  const end = line.at(-1)!;
  const first = losses[0]!;
  const latest = losses[losses.length - 1]!;
  const fmt = (value: number) => value.toFixed(2);
  return (
    <Tile as="section" aria-labelledby="loss-title" className="flex shrink-0 flex-col gap-4">
      <div className="flex items-baseline justify-between">
        <h2 id="loss-title" className="text-section">
          Training loss
        </h2>
        <span className="text-small text-ink-subtle tabular">
          {fmt(first)} → <span className="font-semibold text-ink">{fmt(latest)}</span>
        </span>
      </div>
      <div
        role="img"
        aria-label={`Training loss, from ${fmt(first)} to ${fmt(latest)}`}
        className="relative me-1 h-loss border-b border-hairline"
      >
        <svg
          aria-hidden="true"
          viewBox="0 0 100 100"
          preserveAspectRatio="none"
          className="size-full overflow-visible"
        >
          <polyline
            points={line.map((point) => `${point.x},${point.y}`).join(" ")}
            fill="none"
            className="stroke-ink-muted"
            strokeWidth="1.5"
            strokeLinejoin="round"
            vectorEffect="non-scaling-stroke"
          />
        </svg>
        <span
          aria-hidden="true"
          className="absolute -end-1 size-2 -translate-y-1/2 rounded-full bg-live"
          style={{ top: `${end.y}%` }}
        />
      </div>
    </Tile>
  );
}
