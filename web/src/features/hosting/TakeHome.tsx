import { useState } from "react";
import { useSetElectricityPrice, type OwnerEarnings } from "@/api/hosting";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import { Field } from "@/components/ui/Field";
import { SectionHeader } from "@/components/ui/Headers";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { formatMoney, parseMoney } from "@/lib/money";
import { problemMessage } from "@/lib/problems";

type Costs = OwnerEarnings["costs"];
type Period = Costs["today"];

const COLUMNS: readonly Column[] = [
  { label: "The line", hidden: true },
  { label: "Today", width: "w-1/5", numeric: true },
  { label: "This week", width: "w-1/5", numeric: true },
  { label: "This month", width: "w-1/5", numeric: true },
];

const PERIODS = ["today", "week", "month"] as const;

/**
 * What's really left (ADR 0107): what renters paid, less our share, less tax deducted, less electricity. The money is the
 * ledger's and the payouts'; electricity is an estimate, and every place it's shown says so.
 */
export function TakeHome({ costs }: { costs: Costs | undefined }) {
  const lines: { id: string; label: string; minus: boolean; value: (period: Period) => number | null }[] = [
    { id: "paid", label: "Renters paid", minus: false, value: (period) => period.renterPaidPaise },
    {
      id: "fee",
      label: costs ? `Our ${costs.commissionPercent}%` : "Our share",
      minus: true,
      value: (period) => period.feePaise,
    },
    { id: "tax", label: "Tax deducted", minus: true, value: (period) => period.taxPaise },
    {
      id: "electricity",
      label: "Electricity, about",
      minus: true,
      value: (period) => period.electricityPaise ?? null,
    },
    { id: "left", label: "Left, about", minus: false, value: (period) => period.leftPaise },
  ];
  const assumed = costs !== undefined && costs.month.assumedMinutes > 0;
  return (
    <section aria-labelledby="left-title" className="flex flex-col gap-2" data-testid="take-home">
      <SectionHeader id="left-title">What&apos;s left after electricity</SectionHeader>
      <DataTable fixed caption="What's left after our share, tax and electricity" columns={COLUMNS}>
        {lines.map((line) => (
          <DataRow key={line.id} data-line={line.id}>
            <DataCell className={line.id === "left" ? "font-semibold text-ink" : "text-ink-subtle"}>
              {line.label}
            </DataCell>
            {PERIODS.map((period) => {
              const paise = costs ? line.value(costs[period]) : undefined;
              return (
                <DataCell key={period} numeric className={line.id === "left" ? "font-semibold text-ink" : ""}>
                  <span data-testid={`${line.id}-${period}`}>
                    {paise === undefined ? (
                      <SkeletonLine size="small" width="w-12" />
                    ) : paise === null ? (
                      "—"
                    ) : (
                      <>
                        {line.minus && paise > 0 && "−"}
                        <Money paise={paise} />
                      </>
                    )}
                  </span>
                </DataCell>
              );
            })}
          </DataRow>
        ))}
      </DataTable>
      <p className="max-w-prose text-small text-ink-subtle">
        Electricity is an estimate: the GPU&apos;s measured power while a job runs
        {costs
          ? `${assumed ? ` (${costs.assumedGpuWatts} W where the laptop didn't say)` : ""} plus ${costs.restWatts} W for the rest of the laptop`
          : " plus an allowance for the rest of the laptop"}
        , at your price. Tax is what was taken from payouts made in that time.
      </p>
      {costs && <ElectricityPrice costs={costs} />}
    </section>
  );
}

/** The price a unit on the owner's bill, theirs to change; ours is only a suggestion. */
function ElectricityPrice({ costs }: { costs: Costs }) {
  const save = useSetElectricityPrice();
  const current = costs.pricePaisePerKwh ?? null;
  const [edit, setEdit] = useState<string | null>(null);
  const text = edit ?? (current === null ? "" : asText(current));
  const price = parseMoney(text);
  const invalid = edit !== null && (price === null || price > 100_000);

  return (
    <form
      className="flex max-w-form flex-col gap-2"
      onSubmit={(event) => {
        event.preventDefault();
        if (price !== null && !invalid) {
          save.mutate(price, { onSuccess: () => setEdit(null) });
        }
      }}
    >
      {save.isError && <Banner tone="danger">{problemMessage(save.error)}</Banner>}
      <div className="flex items-end gap-2">
        <Field
          label="Your electricity price a unit (kWh)"
          name="electricityPrice"
          inputMode="decimal"
          value={text}
          onChange={(event) => setEdit(event.target.value)}
          error={invalid ? "Type the price of one unit, as on your bill." : undefined}
          autoComplete="off"
        />
        <Button
          type="submit"
          variant="secondary"
          data-testid="save-electricity"
          busy={save.isPending}
          disabled={edit === null || price === null || invalid}
          why="Type a new price first."
        >
          Save
        </Button>
      </div>
      <p className="text-small text-ink-subtle">
        {current === null
          ? "Set your price to see what electricity takes."
          : costs.suggested
            ? `${formatMoney(current)} is our suggestion. Yours is on your electricity bill.`
            : "From your electricity bill."}
      </p>
    </form>
  );
}

/** A minor-unit amount as it is typed: "8", or "8.50". */
function asText(minor: number): string {
  return (minor / 100).toFixed(minor % 100 === 0 ? 0 : 2);
}
