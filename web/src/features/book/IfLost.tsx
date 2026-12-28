import { useFormContext } from "react-hook-form";
import { Switch } from "@/components/ui/Inputs";
import { Tile } from "@/components/ui/Tile";
import type { BookValues } from "./form";

/**
 * What to do if the laptop goes away while the job runs (ADR 0087): move it, from its last checkpoint if it saved one, to a similar GPU at the same
 * price or less, unless the renter turns that off; then it stops with what it had saved.
 */
export function IfLost() {
  const form = useFormContext<BookValues>();
  const move = form.watch("moveIfLost");
  return (
    <Tile as="section" aria-label="If this laptop goes offline">
      <Switch
        label="If this laptop goes offline, move my job to a similar one at the same price or less"
        hint={
          move
            ? "If it saves checkpoints it carries on from the last one; if not, it starts again. Lost minutes aren't charged."
            : "It stops there, and you keep its last checkpoint if it saved one."
        }
        {...form.register("moveIfLost")}
      />
    </Tile>
  );
}
