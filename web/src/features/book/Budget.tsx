import { useFormContext, useWatch } from "react-hook-form";
import { Field } from "@/components/ui/Field";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { currencySign, formatShort, moneyInput, moneyStep, parseMoney } from "@/lib/money";
import type { BookValues } from "./form";
import { StepTitle } from "./StepTitle";

/**
 * The budget, the session's spending cap (docs/design/redesign/book-finetune-laptop.html "Budget"): the template's
 * chips, "Stop at ₹100", and "Other amount" for one of the renter's own. A template without chips asks for the
 * amount.
 */
export function Budget({ chips }: { chips: number[] }) {
  const form = useFormContext<BookValues>();
  const [budget, other] = useWatch({ control: form.control, name: ["budget", "otherBudget"] });
  const error = form.formState.errors.budget?.message;
  const chosen = parseMoney(budget);
  const typed = other || chips.length === 0;
  const pick = (paise: number | null) => {
    form.setValue("otherBudget", paise === null, { shouldDirty: true });
    if (paise !== null) {
      form.setValue("budget", moneyInput(paise), { shouldDirty: true, shouldValidate: true });
    } else {
      // Typing starts from the amount chosen, ready to change, once its field is drawn.
      setTimeout(() => form.setFocus("budget"), 0);
    }
  };

  return (
    <Tile as="section" aria-labelledby="budget" className="flex flex-col gap-2">
      <StepTitle id="budget" number={null}>
        Budget
      </StepTitle>
      {chips.length > 0 && (
        <div role="group" aria-labelledby="budget" className="segments tabular">
          {chips.map((paise) => (
            <button
              key={paise}
              type="button"
              value={paise}
              aria-pressed={!other && chosen === paise}
              className="segment"
              onClick={() => pick(paise)}
            >
              Stop at {formatShort(paise)}
            </button>
          ))}
          <button
            type="button"
            value="other"
            aria-pressed={other}
            className="segment"
            onClick={() => pick(null)}
          >
            Other amount
          </button>
        </div>
      )}
      {typed ? (
        <Field
          label={`Stop at, in ${currencySign()}`}
          type="number"
          inputMode="decimal"
          step={moneyStep()}
          min={moneyStep()}
          className="max-w-prose"
          hint="It saves its progress and stops if it ever costs this much."
          error={error}
          {...form.register("budget")}
        />
      ) : (
        <p
          className={cn("text-caption", error ? "text-danger" : "text-ink-subtle")}
          role={error ? "alert" : undefined}
        >
          {error ?? "It saves its progress and stops if it ever costs this much."}
        </p>
      )}
    </Tile>
  );
}
