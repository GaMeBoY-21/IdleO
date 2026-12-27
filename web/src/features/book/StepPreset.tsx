import { Check } from "lucide-react";
import { useFormContext, useWatch } from "react-hook-form";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { formatEstimate } from "@/lib/money";
import type { BookValues } from "./form";
import { StepTitle } from "./StepTitle";
import type { PresetOption } from "./steps";
import type { QuoteState } from "./useQuote";

/** "≈ ₹6–8": an option's typical minutes at the price range of the GPUs that fit now; null when there's no range. */
export function optionCost(option: PresetOption, quote: QuoteState | null): string | null {
  const range = quote?.kind === "quoted" ? quote.quote.pricePerHour : null;
  if (!range || option.minutes == null) {
    return null;
  }
  return formatEstimate(range.min * option.minutes, range.max * option.minutes, 60);
}

/**
 * A preset question as option cards (docs/design/redesign/book-finetune-laptop.html "3. How thorough?"): each
 * option's name, its typical time and what that costs at today's prices. Choosing one sets the parameters it names,
 * which Advanced still shows and can change; the choice is kept with the session, so Run again asks the same way.
 */
export function StepPreset({
  number,
  name,
  label,
  help,
  options,
  quote,
}: {
  number: number | null;
  name: string;
  label: string;
  help: string | null;
  options: PresetOption[];
  quote: QuoteState | null;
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
          const cost = optionCost(option, quote);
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
              <span className="text-body font-medium break-words">{option.label}</span>
              <span className={cn("text-caption", selected ? "text-ink" : "text-ink-subtle")}>
                {option.minutes == null ? "Varies" : `About ${option.minutes} min`}
              </span>
              {quote?.kind === "loading" ? (
                <SkeletonLine size="small" width="w-12" />
              ) : (
                <span
                  className={cn("text-small", cost === null && (selected ? "text-ink" : "text-ink-subtle"))}
                >
                  {cost ?? (quote?.kind === "none-free" ? "No GPU free" : "No price yet")}
                </span>
              )}
            </button>
          );
        })}
      </div>
      <p
        className={cn("text-caption", error ? "text-danger" : "text-ink-subtle")}
        role={error ? "alert" : undefined}
      >
        {error ?? help ?? "Typical times, and what they cost on the GPUs free now."}
      </p>
    </Tile>
  );
}
