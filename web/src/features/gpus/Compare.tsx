import { Check, X } from "lucide-react";
import type { Gpu } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { Button } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { cn } from "@/lib/cn";
import { gpuName } from "@/lib/gpu";
import { gpuHref, type ToRun } from "@/lib/gpu-links";
import { best, FIGURES } from "./figures";
import { RentLink } from "./RentLink";
import { FreeState } from "./State";

/**
 * Up to three GPUs side by side, a row for each figure, the best of the row marked with a tick and in weight. A figure
 * nobody has says so and is left out of the judging: it never counts against a GPU.
 */
export function Compare({
  gpus,
  toRun,
  onRemove,
}: {
  gpus: Gpu[];
  toRun: ToRun;
  onRemove: (id: string) => void;
}) {
  const head = (gpu: Gpu) => (
    <div className="flex flex-col items-start gap-2 pb-2 text-small font-normal text-ink">
      <div className="flex w-full items-start justify-between gap-2">
        <AppLink
          href={gpuHref(gpu.id, toRun)}
          className="min-w-0 text-section break-words underline-offset-4 hover:underline"
        >
          {gpuName(gpu.model)}
        </AppLink>
        <Button
          variant="ghost"
          className="px-2"
          aria-label={`Take ${gpuName(gpu.model)} out`}
          onClick={() => onRemove(gpu.id)}
        >
          <X aria-hidden="true" className="size-4" strokeWidth={1.75} />
        </Button>
      </div>
      <div className="flex min-h-control flex-wrap items-center gap-x-4 gap-y-2">
        <FreeState gpu={gpu} wrap className="max-w-full" />
        <RentLink gpu={gpu} toRun={toRun} />
      </div>
    </div>
  );
  const columns: Column[] = [
    { label: "Figure", hidden: true, width: "w-28 md:w-48" },
    ...gpus.map((gpu): Column => ({ label: head(gpu), width: "w-40 md:w-auto align-top" })),
  ];
  return (
    <DataTable caption="GPUs side by side" columns={columns} fixed>
      {FIGURES.map((figure) => {
        const winners = best(figure, gpus);
        return (
          <DataRow key={figure.id} data-figure={figure.id}>
            <DataCell className="text-ink-subtle">{figure.label}</DataCell>
            {gpus.map((gpu) => {
              const value = figure.value(gpu);
              const wins = winners.has(gpu.id);
              return (
                <DataCell
                  key={gpu.id}
                  className={cn(
                    "break-words tabular",
                    wins && "font-semibold",
                    value === null && "text-ink-subtle",
                  )}
                >
                  {value ?? figure.missing}
                  {wins && (
                    <>
                      <Check
                        aria-hidden="true"
                        className="ms-1 inline size-4 text-success"
                        strokeWidth={2.5}
                      />
                      <span className="sr-only">Best</span>
                    </>
                  )}
                </DataCell>
              );
            })}
          </DataRow>
        );
      })}
    </DataTable>
  );
}
