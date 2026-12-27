import {
  forwardRef,
  useId,
  type CSSProperties,
  type ReactNode,
  type SelectHTMLAttributes,
  type TextareaHTMLAttributes,
} from "react";
import { cn } from "@/lib/cn";

/**
 * The form controls beside Field (web/DESIGN.md "Forms"): native elements, styled with the tokens, each with its label
 * close over it and its help or error close under it. A message takes its room as it appears, never before, so every gap
 * in a form is the same. Native controls carry their own keyboard and screen-reader behaviour, and add no code to the
 * bundle.
 */
/** What's under a field: its error, or its help; nothing at all with neither. */
function Message({ id, error, hint }: { id: string; error?: string | undefined; hint?: ReactNode }) {
  const says = error ?? hint;
  return says ? (
    <p id={id} className={cn("text-caption", error ? "appear text-danger" : "text-ink-subtle")}>
      {says}
    </p>
  ) : null;
}

export const TextArea = forwardRef<
  HTMLTextAreaElement,
  TextareaHTMLAttributes<HTMLTextAreaElement> & {
    label: string;
    hideLabel?: boolean;
    error?: string | undefined;
    hint?: ReactNode;
  }
>(function TextArea({ label, hideLabel = false, error, hint, className, rows = 5, ...props }, ref) {
  const id = useId();
  return (
    <div className={cn("field", className)}>
      <label htmlFor={id} className={hideLabel ? "sr-only" : "text-small font-medium"}>
        {label}
      </label>
      <textarea
        ref={ref}
        id={id}
        rows={rows}
        style={{ "--rows": rows } as CSSProperties}
        aria-invalid={error ? true : undefined}
        aria-describedby={error || hint ? `${id}-message` : undefined}
        className="field-control textbox py-2"
        {...props}
      />
      <Message id={`${id}-message`} error={error} hint={hint} />
    </div>
  );
});

export const Select = forwardRef<
  HTMLSelectElement,
  SelectHTMLAttributes<HTMLSelectElement> & {
    label: string;
    hideLabel?: boolean;
    error?: string | undefined;
    hint?: ReactNode;
  }
>(function Select({ label, hideLabel = false, error, hint, className, children, ...props }, ref) {
  const id = useId();
  return (
    <div className={cn("field", className)}>
      <label htmlFor={id} className={hideLabel ? "sr-only" : "text-small font-medium"}>
        {label}
      </label>
      <select
        ref={ref}
        id={id}
        aria-invalid={error ? true : undefined}
        aria-describedby={error || hint ? `${id}-message` : undefined}
        // As wide as its longest option at most its container: a long one in a longer language never widens the page.
        className="field-control max-w-full"
        {...props}
      >
        {children}
      </select>
      <Message id={`${id}-message`} error={error} hint={hint} />
    </div>
  );
});

/**
 * A switch's track and knob (web/DESIGN.md "Colour"): on is a neutral ink fill, never volt, so a page of settings stays
 * calm, and 24 px tall, a whole target (WCAG 2.5.8). Every switch uses these two, the notification table's included.
 */
export const SWITCH_TRACK = "peer switch-track";
export const SWITCH_KNOB = "switch-knob";

/** A yes-or-no setting: a checkbox announced as a switch, with its label beside it. */
export const Switch = forwardRef<
  HTMLInputElement,
  React.InputHTMLAttributes<HTMLInputElement> & {
    label: string;
    error?: string | undefined;
    hint?: ReactNode;
  }
>(function Switch({ label, error, hint, className, ...props }, ref) {
  const id = useId();
  return (
    <div className={cn("flex flex-col", className)}>
      <label htmlFor={id} className="switch">
        <span className="min-w-0 text-small font-medium">{label}</span>
        <span className="relative inline-flex shrink-0 items-center">
          <input
            ref={ref}
            id={id}
            type="checkbox"
            role="switch"
            aria-describedby={error || hint ? `${id}-message` : undefined}
            className={SWITCH_TRACK}
            {...props}
          />
          <span aria-hidden="true" className={SWITCH_KNOB} />
        </span>
      </label>
      <Message id={`${id}-message`} error={error} hint={hint} />
    </div>
  );
});

/**
 * One of a few choices, all visible: a fieldset of radio buttons drawn as one segmented control. `hideLegend` keeps the
 * legend for screen readers only, where a heading above already says what's chosen.
 */
export function RadioGroup({
  legend,
  hideLegend = false,
  options,
  error,
  hint,
  inputProps,
  className,
}: {
  legend: string;
  hideLegend?: boolean;
  options: { value: string; label: string }[];
  error?: string | undefined;
  hint?: ReactNode;
  inputProps: (value: string) => React.InputHTMLAttributes<HTMLInputElement>;
  className?: string;
}) {
  const id = useId();
  return (
    <fieldset
      className={cn("field", className)}
      aria-describedby={error || hint ? `${id}-message` : undefined}
    >
      <legend className={hideLegend ? "sr-only" : "text-small font-medium"}>{legend}</legend>
      <div className="segments">
        {options.map((option) => (
          <label key={option.value} className="segment">
            <input type="radio" value={option.value} {...inputProps(option.value)} />
            <span>{option.label}</span>
          </label>
        ))}
      </div>
      <Message id={`${id}-message`} error={error} hint={hint} />
    </fieldset>
  );
}
