import type { Gpu } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { buttonClasses } from "@/components/ui/Button";
import { gpuName } from "@/lib/gpu";
import { rentHref, type ToRun } from "@/lib/gpu-links";

/** "Rent", the one volt thing on these screens; not there for a GPU that isn't free, whose state says why. */
export function RentLink({
  gpu,
  toRun,
  block = false,
  large = false,
}: {
  gpu: Gpu;
  toRun: ToRun;
  block?: boolean;
  large?: boolean;
}) {
  return gpu.state === "free" ? (
    <AppLink
      href={rentHref(gpu.id, toRun)}
      aria-label={`Rent ${gpuName(gpu.model)}`}
      data-testid="rent"
      className={buttonClasses("primary", block, large)}
    >
      Rent
    </AppLink>
  ) : null;
}
