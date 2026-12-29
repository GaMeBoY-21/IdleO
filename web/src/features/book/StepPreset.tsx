import { Check } from "lucide-react";
import { useFormContext, useWatch } from "react-hook-form";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { formatEstimate } from "@/lib/money";
import type { BookValues } from "./form";
import { StepTitle } from "./StepTitle";
import type { PresetOption } from "./steps";

/** "≈ ₹6": an option's typical minutes at the picked GPU's price; null when it has none. */
export const optionCost = (option: PresetOption, pricePerHour: number): string | null =>
  option.minutes == null
    ? null
    : formatEstimate(pricePerHour * option.minutes, pricePerHour * option.minutes, 60);

/**
 * A preset question as option cards (docs/design/redesign/book-finetune-laptop.html "3. How thorough?"): each
 * option's name, its typical time and what that costs on the picked GPU. Choosing one sets the parameters it names,
 * which Advanced still shows and can change; the choice is kept with the session, so Run again asks the same way.
 */
export function StepPreset({
  number,
  name,
  label,
  help,
  options,
  pricePerHour,
}: {
  number: number | null;
  name: string;
  label: string;
  help: string | null;
  options: PresetOption[];
  /** The picked GPU's. */
  pricePerHour: number;
}) {
  const form = useFormContext<BookValues>();
  const chosen = useWatch({ control: form.control, name: `presets.${name}` });
  const error = form.formState.errors.presets?.[name]?.message;
  const id = `preset-${name}`;
  const choose = (option: PresetOption) => {
    form.setValue(`presets.${name}`, option.id, { shouldDirty: true });
    for (const [param, value] of Object.entries(option.sets)) {
      form.setValue(`params.${param}`, typeof value === "boolean" ? value : String(value), {
        shouldDirty: true,
        shouldValidate: true,
      });
    }
  };

  return (
    <Tile as="section" aria-labelledby={id} className="flex flex-col gap-2">
      <StepTitle id={id} number={number}>
        {label}
      </StepTitle>
      <div role="group" aria-labelledby={id} className="grid grid-cols-3 gap-2 tabular">
        {options.map((option) => {
          const selected = option.id === chosen;
          const cost = optionCost(option, pricePerHour);
          return (
            <button
              key={option.id}
              type="button"
              value={option.id}
              aria-pressed={selected}
              onClick={() => choose(option)}
              className={cn(
                "relative flex min-w-0 flex-col items-start rounded-control px-2 py-2 text-start md:px-4 transition-colors",
                selected
                  ? "bg-surface-4 text-ink ring-1 ring-ink-tertiary"
                  : "bg-surface-2 hover:bg-surface-3",
              )}
            >
              {selected && (
                <Check
                  aria-hidden="true"
                  className="absolute end-2 top-2 size-4 max-md:hidden"
                  strokeWidth={3}
                />
              )}
              <span className="max-w-full text-body font-medium break-words">{option.label}</span>
              <span className={cn("text-caption", selected ? "text-ink" : "text-ink-subtle")}>
                {option.minutes == null ? "Varies" : `About ${option.minutes} min`}
              </span>
              {cost !== null && <span className="text-small">{cost}</span>}
            </button>
          );
        })}
      </div>
      <p
        className={cn("text-caption", error ? "text-danger" : "text-ink-subtle")}
        role={error ? "alert" : undefined}
      >
        {error ?? help ?? "Typical times, and what they cost on this GPU."}
      </p>
    </Tile>
  );
}
