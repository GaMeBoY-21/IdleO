import { Check } from "lucide-react";
import type { ReactNode } from "react";
import { AppLink } from "@/components/ui/AppLink";
import { buttonClasses } from "@/components/ui/Button";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";

/** The grid of a progress line across, by how many steps it has. */
const ACROSS: Record<number, string> = {
  1: "md:grid-cols-1",
  2: "md:grid-cols-2",
  3: "md:grid-cols-3",
  4: "md:grid-cols-4",
};

export interface Step {
  title: string;
  detail: string;
  /** Done, not yet, or still being found out (null). */
  done: boolean | null;
  action?: { href: string; label: string };
  /** In place of `action`: a control of its own (the renter's one-click test job). */
  control?: ReactNode;
}

/**
 * A first run's steps (ADR 0058, web/DESIGN.md "New users"): a progress line, left to right from 768 px and down the
 * page on a phone, each step ticked when done. Only the next step carries an action; with `primary` it is the screen's
 * one primary (a new renter's Home), otherwise a secondary one (the screen has its own). Shown until every step is done.
 */
export function Checklist({
  id,
  title,
  description,
  steps,
  primary = false,
}: {
  id: string;
  title: string;
  description?: ReactNode;
  steps: Step[];
  primary?: boolean;
}) {
  // Drawn only once every step is known, so it never appears and then goes for someone who is done: what a screen
  // kept from an earlier visit is enough, and a first visit draws it with the rest of the screen.
  if (steps.some((step) => step.done === null) || steps.every((step) => step.done === true)) {
    return null;
  }
  const next = steps.findIndex((step) => step.done !== true);
  // Left to right from 768 px for up to four steps; a longer list stays a column, so it never wraps into a second row.
  const across = steps.length <= 4 ? ACROSS[steps.length] : undefined;
  const done = steps.filter((step) => step.done === true).length;
  return (
    <Tile as="section" aria-labelledby={id} className="flex flex-col gap-6">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <div className="flex min-w-0 flex-col gap-1">
          <h2 id={id} className="text-section">
            {title}
          </h2>
          {description && <p className="max-w-prose text-small text-ink-muted">{description}</p>}
        </div>
        <span className="text-small text-ink-subtle tabular">
          {done} of {steps.length} done
        </span>
      </div>
      <ol className={cn("grid grid-cols-1 gap-2", across && `${across} md:gap-0`)}>
        {steps.map((step, index) => {
          const isNext = index === next;
          const last = index === steps.length - 1;
          return (
            <li key={step.title} className={cn("flex gap-4", across && "md:flex-col md:gap-4 md:pe-6")}>
              <div className={cn("flex flex-col items-center gap-2", across && "md:flex-row")}>
                <span
                  aria-hidden="true"
                  className={cn(
                    "flex size-6 shrink-0 items-center justify-center rounded-full text-caption font-medium",
                    step.done === true
                      ? "bg-ink text-canvas"
                      : isNext
                        ? "border border-ink text-ink"
                        : "border border-hairline-strong text-ink-subtle",
                  )}
                >
                  {step.done === true ? <Check className="size-3.5" strokeWidth={2.5} /> : index + 1}
                </span>
                {!last && (
                  <span
                    aria-hidden="true"
                    className={cn(
                      "w-px flex-1",
                      across && "md:h-px md:w-auto",
                      step.done === true ? "bg-ink" : "bg-hairline-strong",
                    )}
                  />
                )}
              </div>
              <div className={cn("flex min-w-0 flex-1 flex-col gap-1 pb-2", across && "md:pb-0")}>
                <p className={cn("text-button", step.done === true ? "text-ink-subtle" : "text-ink")}>
                  {step.title}
                  <span className="sr-only">{step.done === true ? ": done" : ": to do"}</span>
                </p>
                {/* In a column, a step that's done is one line: what's left is what the list is for. */}
                {(across || step.done !== true) && (
                  <p className={cn("text-small", step.done === true ? "text-ink-subtle" : "text-ink-muted")}>
                    {step.detail}
                  </p>
                )}
                {isNext && step.done === false && (
                  <div className="pt-2">
                    {step.control ??
                      (step.action && (
                        <AppLink
                          href={step.action.href}
                          className={buttonClasses(primary ? "primary" : "secondary")}
                        >
                          {step.action.label}
                        </AppLink>
                      ))}
                  </div>
                )}
              </div>
            </li>
          );
        })}
      </ol>
    </Tile>
  );
}
