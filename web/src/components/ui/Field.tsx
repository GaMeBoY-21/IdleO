import { forwardRef, useId, type InputHTMLAttributes, type ReactNode } from "react";
import { cn } from "@/lib/cn";

/**
 * A labelled input (web/DESIGN.md "Forms"): its label close over it, its help or error close under it, and no room held
 * for either while there's none, so every gap in a form is the same. An error rings the field in red.
 */
export const Field = forwardRef<
  HTMLInputElement,
  InputHTMLAttributes<HTMLInputElement> & {
    label: string;
    /** For screen readers only, where a heading above already names the field. */
    hideLabel?: boolean;
    error?: string | undefined;
    hint?: ReactNode;
  }
>(function Field({ label, hideLabel = false, error, hint, className, ...props }, ref) {
  const id = useId();
  const messageId = `${id}-message`;
  return (
    <div className={cn("field", className)}>
      <label htmlFor={id} className={hideLabel ? "sr-only" : "text-small font-medium"}>
        {label}
      </label>
      <input
        ref={ref}
        id={id}
        aria-invalid={error ? true : undefined}
        aria-describedby={error || hint ? messageId : undefined}
        className="field-control"
        {...props}
      />
      {(error || hint) && (
        <p id={messageId} className={cn("text-caption", error ? "appear text-danger" : "text-ink-subtle")}>
          {error ?? hint}
        </p>
      )}
    </div>
  );
});
