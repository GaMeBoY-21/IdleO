import type { Gpu } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { Tile } from "@/components/ui/Tile";
import { gigabytes, gpuName } from "@/lib/gpu";
import { gpuHref, type ToRun } from "@/lib/gpu-links";
import { formatMoney } from "@/lib/money";
import { cardLine } from "./figures";
import { ComparePick } from "./Pick";
import { RentLink } from "./RentLink";
import { FreeState } from "./State";

export interface ListProps {
  gpus: Gpu[];
  toRun: ToRun;
  compared: string[];
  onCompare: (id: string, picked: boolean) => void;
  full: boolean;
}

/** The GPUs as cards (web/DESIGN.md "Workspace"): the GPU large, then its memory and price, one quiet line, and Rent. */
export function GpuCards({ gpus, toRun, compared, onCompare, full }: ListProps) {
  return (
    <ul className="gpu-cards" data-testid="gpus">
      {gpus.map((gpu) => (
        <Tile as="li" key={gpu.id} className="flex flex-col gap-4" data-gpu={gpu.id} data-state={gpu.state}>
          <div className="flex flex-col gap-1">
            <h2 className="text-figure break-words">
              <AppLink href={gpuHref(gpu.id, toRun)} className="underline-offset-4 hover:underline">
                {gpuName(gpu.model)}
              </AppLink>
            </h2>
            <p className="flex flex-wrap items-baseline justify-between gap-x-4 text-body tabular">
              <span>{gigabytes(gpu.gpuMemoryMb)} GPU memory</span>
              <span>
                <span className="text-card font-semibold">{formatMoney(gpu.pricePerHour, gpu.currency)}</span>
                <span className="text-small text-ink-subtle"> an hour</span>
              </span>
            </p>
            <p className="text-small text-ink-subtle tabular">{cardLine(gpu)}</p>
          </div>
          <div className="mt-auto flex min-h-control items-center gap-4 pointer-coarse:min-h-touch">
            <FreeState gpu={gpu} />
            <span className="ms-auto">
              <ComparePick
                gpu={gpu}
                picked={compared.includes(gpu.id)}
                full={full}
                onChange={(picked) => onCompare(gpu.id, picked)}
              />
            </span>
            <RentLink gpu={gpu} toRun={toRun} />
          </div>
        </Tile>
      ))}
    </ul>
  );
}
