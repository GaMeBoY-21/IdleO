import { useFormContext } from "react-hook-form";
import type { Template } from "@/api/queries";
import { RadioGroup, Switch } from "@/components/ui/Inputs";
import { Tile } from "@/components/ui/Tile";
import type { BookValues } from "./form";

const NEVER =
  "Not repeatable: it's never started again. It ends there, and you keep its last checkpoint if it saved one.";

/** What each of the three answers means, for code we know nothing about. */
const MEANS: Record<BookValues["ifLost"], string> = {
  carry:
    "It carries on from its last checkpoint on a similar laptop at the same price or less. If it hasn't saved one, it ends there. Lost minutes aren't charged.",
  again:
    "Restartable: with no checkpoint it starts from the beginning on another laptop, and that first try costs nothing. Choose this only if running it twice does no harm.",
  never: NEVER,
};

/**
 * What the job does if its laptop goes away while it runs (ADR 0087, ADR 0095), said before renting. A service whose job
 * we know says which kind it is, and can only be told not to move; code of the renter's own they say for themselves, and
 * it isn't started again from the beginning unless they ask.
 */
export function IfLost({ template }: { template: Template }) {
  const form = useFormContext<BookValues>();
  const chosen = form.watch("ifLost");
  const kind = template.jobKind;
  return (
    <Tile as="section" aria-label="If this laptop goes offline">
      {kind ? (
        <Switch
          label="If this laptop goes offline, move my job to a similar one at the same price or less"
          hint={
            chosen === "never"
              ? NEVER
              : kind === "resumable"
                ? "Resumable: it saves checkpoints as it goes and carries on from the last one. Lost minutes aren't charged."
                : "Restartable: it starts again from the beginning, and that first try costs nothing."
          }
          checked={chosen !== "never"}
          onChange={(event) => form.setValue("ifLost", event.target.checked ? "carry" : "never")}
        />
      ) : (
        <RadioGroup
          legend="If this laptop goes offline"
          options={[
            { value: "carry", label: "Carry on" },
            { value: "again", label: "Start again" },
            { value: "never", label: "Never run twice" },
          ]}
          hint={MEANS[chosen]}
          inputProps={() => form.register("ifLost")}
        />
      )}
    </Tile>
  );
}
