import { forwardRef } from "react";
import type { UsernameCheck } from "@/api/usernames";
import { LONGEST, SHORTEST } from "@/api/usernames";
import { Field } from "@/components/ui/Field";
import { problemMessage } from "@/lib/problems";

/** What the person reads under the field, and whether it's a problem. */
export function verdict(
  typed: string,
  answer: UsernameCheck | undefined,
  checking: boolean,
  error: unknown,
): { text: string; problem: boolean } | null {
  const name = typed.trim();
  if (name.length === 0) {
    return null;
  }
  if (name.length < SHORTEST) {
    return { text: `Use at least ${SHORTEST} characters.`, problem: false };
  }
  if (name.length > LONGEST) {
    return { text: `Use at most ${LONGEST} characters.`, problem: true };
  }
  if (error) {
    return { text: problemMessage(error), problem: true };
  }
  if (checking || !answer) {
    return { text: "Checking…", problem: false };
  }
  switch (answer.status) {
    case "available":
      return { text: `@${answer.name} is free.`, problem: false };
    case "yours":
      return { text: `@${answer.name} is your username now.`, problem: false };
    case "taken":
      return { text: `@${answer.name} is taken.`, problem: true };
    case "reserved":
      return { text: "That name is kept for IdleO.", problem: true };
    default:
      return { text: answer.detail ?? "That name can't be used.", problem: true };
  }
}

/**
 * The username box (ADR 0077): an @ before what's typed, the live answer under it, and free names to pick from when the
 * one typed is taken. Shared by the first-sign-in step and Account's Profile.
 */
export const UsernameField = forwardRef<
  HTMLInputElement,
  {
    value: string;
    onChange: (value: string) => void;
    answer: UsernameCheck | undefined;
    checking: boolean;
    error: unknown;
    /** A refusal from choosing it, which outranks the check. */
    refused?: string | undefined;
  }
>(function UsernameField({ value, onChange, answer, checking, error, refused }, ref) {
  const said = verdict(value, answer, checking, error);
  const suggestions =
    !checking && answer && (answer.status === "taken" || answer.status === "reserved")
      ? answer.suggestions
      : [];
  return (
    <div className="flex flex-col gap-2">
      <Field
        ref={ref}
        label="Username"
        data-testid="username"
        value={value}
        autoComplete="username"
        autoCapitalize="none"
        autoCorrect="off"
        spellCheck={false}
        maxLength={LONGEST + 4}
        inputMode="text"
        aria-busy={checking || undefined}
        error={refused ?? (said?.problem ? said.text : undefined)}
        hint={
          said && !said.problem ? (
            <span aria-live="polite" data-testid="username-free">
              {said.text}
            </span>
          ) : (
            "Letters, digits, . and _"
          )
        }
        onChange={(event) => onChange(event.target.value.replace(/^@+/, ""))}
      />
      {suggestions.length > 0 && (
        <div
          className="flex flex-wrap items-center gap-2"
          aria-label="Free names like it"
          role="group"
          data-testid="username-suggestions"
        >
          <span className="text-caption text-ink-subtle">Try</span>
          {suggestions.map((suggestion) => (
            <button
              key={suggestion}
              type="button"
              className="min-h-control pointer-coarse:min-h-touch rounded-control border border-hairline-strong bg-surface-1 px-4 text-small text-ink hover:bg-surface-2"
              onClick={() => onChange(suggestion)}
            >
              @{suggestion}
            </button>
          ))}
        </div>
      )}
    </div>
  );
});
