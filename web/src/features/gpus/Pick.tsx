import type { Gpu } from "@/api/gpus";
import { gpuName } from "@/lib/gpu";

/** A tick to put a GPU beside others, up to three. */
export function ComparePick({
  gpu,
  picked,
  full,
  onChange,
  bare = false,
}: {
  gpu: Gpu;
  picked: boolean;
  /** Three are picked already. */
  full: boolean;
  onChange: (picked: boolean) => void;
  /** In a table, where the column says what it is. */
  bare?: boolean;
}) {
  return (
    <label className="inline-flex min-h-6 cursor-pointer items-center gap-2 text-small text-ink-subtle pointer-coarse:min-h-touch">
      <input
        type="checkbox"
        name="compare"
        value={gpu.id}
        checked={picked}
        disabled={!picked && full}
        aria-label={`Compare ${gpuName(gpu.model)}`}
        onChange={(event) => onChange(event.target.checked)}
      />
      {!bare && "Compare"}
    </label>
  );
}
