import { classesGb } from "../../../../api/gpu-classes.json";
import { useTypicalPrices } from "@/api/typical-prices";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { SectionHeader } from "@/components/ui/Headers";
import { formatMoneyRange } from "@/lib/money";

/**
 * With nothing online: the kinds of GPU people's laptops here can have (ADR 0085), by memory, each with what one that size
 * usually asks an hour. Kinds, never a laptop: none of these is online, and the page says so first.
 */
export function KindsTaken() {
  const prices = useTypicalPrices(true);
  const of = (gb: number) => prices.data?.classes.find((each) => each.gpuMemoryGb === gb);
  return (
    <section aria-labelledby="kinds-title" className="flex flex-col gap-2">
      <SectionHeader id="kinds-title">The GPUs you&apos;ll find here</SectionHeader>
      <p className="text-small text-ink-subtle">
        Gaming laptops and desktops with an NVIDIA GTX 16 series or any RTX card.
        {prices.data && " This is what each size usually costs."}
      </p>
      <DataTable
        caption="Kinds of GPU, by memory"
        fixed
        columns={[{ label: "GPU memory" }, { label: "Usual price an hour", numeric: true }]}
      >
        {classesGb.map((gb) => {
          const range = of(gb)?.typicalPricePaisePerHour;
          return (
            <DataRow key={gb}>
              <DataCell>{gb} GB</DataCell>
              <DataCell numeric>{range ? formatMoneyRange(range.min, range.max) : "—"}</DataCell>
            </DataRow>
          );
        })}
      </DataTable>
    </section>
  );
}
