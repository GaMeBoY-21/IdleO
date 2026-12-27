import { useGpus } from "@/api/gpus";
import type { Template } from "@/api/queries";
import { AppLink } from "@/components/ui/AppLink";
import { cardLine } from "@/features/gpus/figures";
import { gigabytes, gpuName } from "@/lib/gpu";
import { gpusHref, rentHref, type ToRun } from "@/lib/gpu-links";
import { formatMoney } from "@/lib/money";

/**
 * Other GPUs free now that can run this, up to three, for a renter whose GPU went: each is theirs to choose, never chosen
 * for them. Choosing one keeps the answers and the files.
 */
export function OtherGpus({
  template,
  minMb,
  not,
  toRun,
}: {
  template: Template | undefined;
  /** The memory this job needs. */
  minMb: number;
  /** The one that went. */
  not: string | null;
  toRun: ToRun;
}) {
  const others = useGpus({
    free: true,
    sort: "best",
    limit: 4,
    ...(template ? { templateId: template.id } : {}),
    ...(minMb > 0 ? { minGpuMemoryMb: minMb } : {}),
  });
  const gpus = (others.data?.gpus ?? []).filter((gpu) => gpu.id !== not).slice(0, 3);
  if (others.data === undefined) {
    return null;
  }
  if (gpus.length === 0) {
    return (
      <p className="text-small" data-testid="other-gpus" data-state="none">
        No other GPU that can run this is free just now.{" "}
        <AppLink href={gpusHref(toRun)} className="underline underline-offset-4">
          Be told when one is
        </AppLink>
      </p>
    );
  }
  return (
    <div className="flex flex-col gap-2" data-testid="other-gpus">
      <p className="text-small font-medium">Free now, and can run this</p>
      <ul className="divide-y divide-hairline border-y border-hairline">
        {gpus.map((gpu) => (
          <li key={gpu.id} className="flex items-center justify-between gap-4 py-2 text-small tabular">
            <span className="flex min-w-0 flex-col">
              <span className="font-medium">
                {gpuName(gpu.model)} · {gigabytes(gpu.gpuMemoryMb)}
              </span>
              <span className="text-ink-subtle">
                {formatMoney(gpu.pricePerHour, gpu.currency)} an hour · {cardLine(gpu)}
              </span>
            </span>
            <AppLink
              href={rentHref(gpu.id, toRun)}
              aria-label={`Use ${gpuName(gpu.model)} instead`}
              className="shrink-0 underline underline-offset-4"
            >
              Use this
            </AppLink>
          </li>
        ))}
      </ul>
    </div>
  );
}
