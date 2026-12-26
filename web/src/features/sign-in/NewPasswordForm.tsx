import { useState, type ReactNode } from "react";
import { passwordChosen } from "@/api/ways-in";
import { emailSignIn } from "@/auth/email";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { PasswordField } from "./PasswordField";
import { passwordProblem, SHORTEST } from "./password-rules";

/** The browser gives the password to the sign-in provider; our API is told only that there is one now. */
export async function setPassword(password: string): Promise<void> {
  await emailSignIn.setPassword(password);
  await passwordChosen();
}

/** Choosing a password (ADR 0084), at sign-up and in Account. */
export function NewPasswordForm({
  email,
  username,
  submit,
  large = false,
  save,
  say,
  children,
}: {
  email: string;
  username: string | null;
  submit: string;
  /** The sign-in screen's full-width button. */
  large?: boolean;
  save: (password: string) => Promise<void>;
  /** What a failure says; null for one the caller answers itself. */
  say: (failure: unknown) => string | null;
  /** The other choice beside the button. */
  children?: ReactNode;
}) {
  const [password, setTyped] = useState("");
  const [flagged, setFlagged] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const problem = passwordProblem(password, { email, username });

  const submitted = async () => {
    setFlagged(true);
    setError(null);
    if (problem) {
      return;
    }
    setBusy(true);
    try {
      await save(password);
    } catch (failure) {
      setError(say(failure));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form
      noValidate
      data-testid="new-password-form"
      className="flex flex-col gap-2"
      onSubmit={(event) => {
        event.preventDefault();
        void submitted();
      }}
    >
      {error && <Banner tone="danger">{error}</Banner>}
      {/* Whose password it is, for a password manager to save it under. */}
      <input
        type="text"
        name="username"
        autoComplete="username"
        value={email}
        readOnly
        tabIndex={-1}
        aria-hidden="true"
        className="sr-only"
      />
      <PasswordField
        label="New password"
        name="new-password"
        autoComplete="new-password"
        value={password}
        error={flagged ? problem : undefined}
        hint={`At least ${SHORTEST} characters.`}
        onChange={(event) => setTyped(event.target.value)}
      />
      <div className={large ? "flex flex-col gap-2" : "flex flex-wrap gap-2"}>
        <Button type="submit" large={large} block={large} busy={busy}>
          {submit}
        </Button>
        {children}
      </div>
    </form>
  );
}
