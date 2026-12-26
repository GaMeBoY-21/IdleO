import { forwardRef, useState, type ComponentProps } from "react";
import { Field } from "@/components/ui/Field";

/** A password's field, with a button on its label's line to show what's typed. */
export const PasswordField = forwardRef<HTMLInputElement, Omit<ComponentProps<typeof Field>, "type">>(
  function PasswordField(props, ref) {
    const [shown, setShown] = useState(false);
    return (
      <div className="relative">
        <Field
          ref={ref}
          {...props}
          type={shown ? "text" : "password"}
          autoCapitalize="none"
          spellCheck={false}
        />
        <button
          type="button"
          data-testid="show-password"
          aria-pressed={shown}
          aria-label="Show the password"
          className="absolute -end-2 -top-2.5 flex min-h-9 items-center px-2 text-small text-ink-muted underline-offset-4 hover:underline"
          onClick={() => setShown(!shown)}
        >
          {shown ? "Hide" : "Show"}
        </button>
      </div>
    );
  },
);
