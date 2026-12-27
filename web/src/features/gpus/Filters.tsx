import { useState } from "react";
import { classesGb } from "../../../../api/gpu-classes.json";
import type { GpuPage } from "@/api/gpus";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Select } from "@/components/ui/Inputs";
import { countryName } from "@/lib/countries";
import { gpuName } from "@/lib/gpu";
import { currencySign, moneyStep } from "@/lib/money";
import { FEW, FILTERS, MORE, SORTS, sortOf } from "./search";

type Change = (change: Record<string, string | null>) => void;

const sizes = (values: number[], unit: string) =>
  values.map((value) => ({ value: String(value), label: `${value} ${unit} or more` }));

/** The choices behind "More filters", each on the figure a laptop reports or we measured. */
const CHOICES = {
  net: { label: "Download", options: sizes([10, 25, 50, 100, 200], "Mbps") },
  cores: { label: "Processor cores", options: sizes([4, 6, 8, 12, 16], "cores") },
  ram: { label: "Memory (RAM)", options: sizes([8, 16, 32, 64], "GB") },
  disk: { label: "Free disk", options: sizes([20, 50, 100, 250], "GB") },
  cuda: {
    label: "CUDA",
    options: ["11.8", "12.1", "12.4", "12.8"].map((version) => ({
      value: version,
      label: `${version} or newer`,
    })),
  },
} as const;

function Choice({
  name,
  label,
  options,
  search,
  onChange,
}: {
  name: string;
  label: string;
  options: readonly { value: string; label: string }[];
  search: URLSearchParams;
  onChange: Change;
}) {
  return (
    <Select
      label={label}
      name={name}
      value={search.get(name) ?? ""}
      onChange={(event) => onChange({ [name]: event.target.value || null })}
    >
      <option value="">Any</option>
      {options.map((option) => (
        <option key={option.value} value={option.value}>
          {option.label}
        </option>
      ))}
    </Select>
  );
}

/**
 * How the list is ordered and narrowed, one row, each choice applied as it's made. With only a few laptops online that's
 * the order and "Free now": filters over eight cards only hide them. With more, a row of the ones people use most, and
 * the rest behind "More filters", open from the start while one of them is on.
 */
export function Filters({
  search,
  page,
  onChange,
}: {
  search: URLSearchParams;
  page: Pick<GpuPage, "online" | "models" | "countries"> | undefined;
  onChange: Change;
}) {
  const on = (names: readonly string[]) => names.some((name) => search.has(name));
  const all = (page?.online ?? 0) > FEW || on(FILTERS);
  const [opened, setOpened] = useState<boolean | null>(null);
  const more = opened ?? on(MORE);
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-end gap-2">
        <Select
          label="Order"
          name="sort"
          value={sortOf(search)}
          onChange={(event) => onChange({ sort: event.target.value === "best" ? null : event.target.value })}
        >
          {Object.entries(SORTS).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </Select>
        {all && (
          <>
            <Choice
              name="model"
              label="GPU"
              options={(page?.models ?? []).map((model) => ({ value: model, label: gpuName(model) }))}
              search={search}
              onChange={onChange}
            />
            <Choice
              name="memory"
              label="GPU memory"
              options={sizes(classesGb, "GB")}
              search={search}
              onChange={onChange}
            />
            <Field
              label={`Most an hour, in ${currencySign()}`}
              name="max"
              type="number"
              inputMode="decimal"
              step={moneyStep()}
              min={moneyStep()}
              defaultValue={search.get("max") ?? ""}
              onBlur={(event) => onChange({ max: event.target.value || null })}
              onKeyDown={(event) => {
                if (event.key === "Enter") {
                  onChange({ max: event.currentTarget.value || null });
                }
              }}
            />
          </>
        )}
        <label className="inline-flex min-h-control cursor-pointer items-center gap-2 px-2 text-small font-medium pointer-coarse:min-h-touch">
          <input
            type="checkbox"
            name="free"
            checked={search.get("free") === "1"}
            onChange={(event) => onChange({ free: event.target.checked ? "1" : null })}
          />
          Free now
        </label>
        {all && (
          <Button variant="ghost" aria-expanded={more} onClick={() => setOpened(!more)}>
            More filters
          </Button>
        )}
        {on(FILTERS) && (
          <Button
            variant="quiet"
            data-testid="clear-filters"
            onClick={() => onChange(Object.fromEntries(FILTERS.map((name) => [name, null])))}
          >
            Clear
          </Button>
        )}
      </div>
      {all && more && (
        <div className="flex flex-wrap items-end gap-2">
          <Choice
            name="reliability"
            label="Reliability"
            options={[{ value: "good", label: "Good" }]}
            search={search}
            onChange={onChange}
          />
          {Object.entries(CHOICES).map(([name, choice]) => (
            <Choice key={name} name={name} {...choice} search={search} onChange={onChange} />
          ))}
          {(page?.countries.length ?? 0) > 0 && (
            <Choice
              name="country"
              label="Country"
              options={page!.countries.map((code) => ({ value: code, label: countryName(code) }))}
              search={search}
              onChange={onChange}
            />
          )}
        </div>
      )}
    </div>
  );
}
