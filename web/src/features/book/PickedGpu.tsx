import type { Gpu } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { cardLine } from "@/features/gpus/figures";
import { FreeState } from "@/features/gpus/State";
import { gigabytes, gpuName } from "@/lib/gpu";
import { gpusHref, type ToRun } from "@/lib/gpu-links";
import { formatMoney } from "@/lib/money";

/** The GPU being rented, always in view: its name, memory, price an hour and whether it's still free, and "Change". */
export function PickedGpu({
  gpu,
  price,
  toRun,
  offline = false,
  estimate = null,
}: {
  gpu: Gpu;
  /** The price it's rented at: what the renter has seen and agreed to. */
  price: number;
  toRun: ToRun;
  offline?: boolean;
  /** "≈ ₹18" for the time this usually takes. */
  estimate?: string | null;
}) {
  return (
    <div
      className="flex flex-col gap-1"
      data-testid="picked-gpu"
      data-state={offline ? "offline" : gpu.state}
    >
      <div className="flex items-baseline justify-between gap-4">
        <p className="min-w-0 text-section break-words">{gpuName(gpu.model)}</p>
        <AppLink href={gpusHref(toRun)} className="shrink-0 text-small underline underline-offset-4">
          Change
        </AppLink>
      </div>
      <p className="flex flex-wrap items-baseline justify-between gap-x-4 text-body tabular">
        <span>{gigabytes(gpu.gpuMemoryMb)} GPU memory</span>
        <span>
          <span className="text-card font-semibold">{formatMoney(price, gpu.currency)}</span>
          <span className="text-small text-ink-subtle"> an hour</span>
        </span>
      </p>
      <div className="flex flex-wrap items-center justify-between gap-x-4 text-small text-ink-subtle tabular">
        {offline ? <span>Not online any more</span> : <FreeState gpu={gpu} />}
        {estimate && <span>{estimate} for this</span>}
      </div>
      {gpu.jobMemoryMb != null && (
        <p className="text-small text-ink-subtle tabular">
          Your job gets up to {gigabytes(gpu.jobMemoryMb)} of memory
        </p>
      )}
      <p className="text-small text-ink-subtle tabular max-md:hidden">{cardLine(gpu)}</p>
    </div>
  );
}
