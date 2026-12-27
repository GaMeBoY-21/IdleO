import { Mail } from "lucide-react";
import type { ReactNode } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm } from "react-hook-form";
import * as z from "zod/mini";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { PasswordField } from "./PasswordField";

// zod/mini: the same checks as Zod's classic API, a fraction of the weight on the sign-in screen (ADR 0018).
const email = z
  .string()
  .check(
    z.trim(),
    z.minLength(1, "Enter your email address."),
    z.regex(z.regexes.email, "That doesn't look like an email address."),
  );
const schema = z.object({ email });
const withPassword = z.object({ email, password: z.string().check(z.minLength(1, "Enter your password.")) });

export interface EmailValues {
  email: string;
  /** Only when the form asks for one. */
  password?: string;
}

/** One email field, a password's under it where one signs in (ADR 0084), and the button; validated before anything is sent. */
export function EmailForm({
  label,
  submit,
  onSubmit,
  defaultEmail,
  onForgot,
  onInstead,
  children,
}: {
  label: string;
  submit: string;
  onSubmit: (values: EmailValues) => Promise<void>;
  defaultEmail?: string;
  /** Given, the form asks for a password too, with this for someone who has forgotten theirs. */
  onForgot?: (email: string) => void;
  /** A code in place of the password, with the address typed so far, checked: undefined when it isn't one yet. */
  onInstead?: (email: string | undefined) => Promise<void>;
  /** Another way in, sharing the row under the button. */
  children?: ReactNode;
}) {
  const password = onForgot !== undefined;
  const form = useForm<EmailValues>({
    resolver: zodResolver(password ? withPassword : schema),
    defaultValues: { email: defaultEmail ?? "", ...(password ? { password: "" } : {}) },
  });
  const typed = () => z.safeParse(email, form.getValues("email")).data;
  return (
    <form
      noValidate
      data-testid="email-form"
      onSubmit={(event) => void form.handleSubmit(onSubmit)(event)}
      className="flex flex-col gap-4"
    >
      <Field
        label={label}
        type="email"
        autoComplete={password ? "username" : "email"}
        inputMode="email"
        error={form.formState.errors.email?.message}
        {...form.register("email")}
      />
      {onForgot && (
        <PasswordField
          label="Password"
          autoComplete="current-password"
          error={form.formState.errors.password?.message}
          beside={
            <button
              type="button"
              data-testid="forgot-password"
              className="password-forgot"
              onClick={() => onForgot(form.getValues("email"))}
            >
              Forgot your password?
            </button>
          }
          {...form.register("password")}
        />
      )}
      <Button type="submit" large block busy={form.formState.isSubmitting}>
        {submit}
      </Button>
      {(onInstead || children) && (
        <div className="flex gap-2">
          {onInstead && (
            <Button
              variant="secondary"
              large
              block
              data-testid="code-instead"
              onClick={() => void onInstead(typed())}
            >
              <Mail aria-hidden="true" className="size-4" strokeWidth={1.75} />
              Email me a code
            </Button>
          )}
          {children}
        </div>
      )}
    </form>
  );
}
