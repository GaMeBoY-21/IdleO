import { forwardRef, useState, type ComponentProps, type ReactNode } from "react";
import { Field } from "@/components/ui/Field";

/** A password's field, with a button in its end to show what's typed, and what's for its label's line (`beside`). */
export const PasswordField = forwardRef<
  HTMLInputElement,
  Omit<ComponentProps<typeof Field>, "type"> & { beside?: ReactNode }
>(function PasswordField({ beside, ...props }, ref) {
  const [shown, setShown] = useState(false);
  return (
    <div className="password">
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
        className="password-show"
        onClick={() => setShown(!shown)}
      >
        {shown ? "Hide" : "Show"}
      </button>
      {beside}
    </div>
  );
});
