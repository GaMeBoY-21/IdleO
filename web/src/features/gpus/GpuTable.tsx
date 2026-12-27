import type { Gpu } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { cn } from "@/lib/cn";
import { gpuName } from "@/lib/gpu";
import { gpuHref } from "@/lib/gpu-links";
import { FIGURES, type Figure } from "./figures";
import type { ListProps } from "./GpuCards";
import { ComparePick } from "./Pick";
import { RentLink } from "./RentLink";
import { FreeState } from "./State";

const figure = (id: string): Figure => FIGURES.find((each) => each.id === id)!;
/** The columns, and those that give way on a narrower laptop. */
const SHOWN: { figure: Figure; label: string; roomy?: boolean }[] = [
  { figure: figure("gpu-memory"), label: "Memory" },
  { figure: figure("price"), label: "An hour" },
  { figure: figure("speed"), label: "Speed" },
  { figure: figure("reliability"), label: "Reliability" },
  { figure: figure("download"), label: "Download" },
  { figure: figure("cores"), label: "Cores", roomy: true },
  { figure: figure("memory"), label: "RAM", roomy: true },
];
const COLUMNS: Column[] = [
  { label: "GPU" },
  ...SHOWN.map((shown): Column => ({
    label: shown.label,
    numeric: true,
    ...(shown.roomy ? { width: "roomy" } : {}),
  })),
  { label: "Now", width: "ps-4" },
  { label: "Compare", hidden: true },
  { label: "Rent", hidden: true },
];

/** The same GPUs as a table, a row each, for someone who reads figures down a column. */
export function GpuTable({ gpus, toRun, compared, onCompare, full }: ListProps) {
  const value = (gpu: Gpu, of: Figure) => {
    const text = of.value(gpu);
    return text ?? <span className="text-ink-subtle">{of.missing}</span>;
  };
  return (
    <DataTable caption="GPUs" columns={COLUMNS}>
      {gpus.map((gpu) => (
        <DataRow key={gpu.id} data-gpu={gpu.id} data-state={gpu.state}>
          <DataCell>
            <AppLink
              href={gpuHref(gpu.id, toRun)}
              className="font-medium text-ink underline-offset-4 hover:underline"
            >
              {gpuName(gpu.model)}
            </AppLink>
          </DataCell>
          {SHOWN.map((shown) => (
            <DataCell
              key={shown.figure.id}
              numeric
              className={cn("whitespace-nowrap", shown.roomy && "roomy")}
            >
              {value(gpu, shown.figure)}
            </DataCell>
          ))}
          <DataCell className="ps-4">
            <FreeState gpu={gpu} />
          </DataCell>
          <DataCell>
            <ComparePick
              gpu={gpu}
              picked={compared.includes(gpu.id)}
              full={full}
              onChange={(picked) => onCompare(gpu.id, picked)}
            />
          </DataCell>
          <DataCell numeric className="w-20">
            <RentLink gpu={gpu} toRun={toRun} />
          </DataCell>
        </DataRow>
      ))}
    </DataTable>
  );
}
