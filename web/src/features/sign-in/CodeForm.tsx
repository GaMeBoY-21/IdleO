import { useEffect, useRef, useState, type ReactNode } from "react";
import { askForEmailCode, confirmEmailCode, type EmailCodeAsked } from "@/api/ways-in";
import { ApiError } from "@/api/errors";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { codeMessage } from "./code-messages";

/** Our API sends another code after this long (EmailCodes.AGAIN_AFTER). Counted here from the answer, never by its clock. */
const AGAIN_AFTER_S = 30;

/**
 * The 6-digit code we emailed (ADR 0084): signing in, adding an email, or proving it's the person before a password changes.
 * The right one gives the provider's own code, which `onConfirmed` finishes with.
 */
export function CodeForm({
  email,
  asked: first,
  submit,
  large = false,
  onConfirmed,
  children,
}: {
  email: string;
  asked: EmailCodeAsked;
  submit: string;
  /** The sign-in screen's full-width buttons. */
  large?: boolean;
  onConfirmed: (linkCode: string) => Promise<void>;
  /** The way out, beside the buttons. */
  children?: ReactNode;
}) {
  const [asked, setAsked] = useState(first);
  const [code, setCode] = useState("");
  const [codeError, setCodeError] = useState<string | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<"confirm" | "again" | null>(null);
  const [wait, setWait] = useState(AGAIN_AFTER_S);

  const field = useRef<HTMLInputElement>(null);

  // The person has just asked for a code, so the cursor goes straight to where it's typed.
  useEffect(() => field.current?.focus(), []);

  useEffect(() => {
    if (wait === 0) {
      return;
    }
    const timer = setTimeout(() => setWait(wait - 1), 1000);
    return () => clearTimeout(timer);
  }, [wait]);

  const confirm = async () => {
    setError(null);
    if (code.length !== 6) {
      setCodeError("Enter the 6-digit code from the email.");
      return;
    }
    setCodeError(undefined);
    setBusy("confirm");
    try {
      await onConfirmed(await confirmEmailCode(asked, code));
    } catch (failure) {
      if (failure instanceof ApiError && failure.type === "/problems/email-code-wrong") {
        setCodeError(codeMessage(failure));
      } else {
        setError(codeMessage(failure));
      }
    } finally {
      setBusy(null);
    }
  };

  const again = async () => {
    setError(null);
    setCodeError(undefined);
    setBusy("again");
    try {
      setAsked(await askForEmailCode(email));
      setCode("");
      setWait(AGAIN_AFTER_S);
    } catch (failure) {
      setError(codeMessage(failure));
    } finally {
      setBusy(null);
    }
  };

  return (
    <form
      noValidate
      data-testid="code-form"
      className="flex flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        void confirm();
      }}
    >
      <p className="text-small text-ink-subtle">
        We sent a 6-digit code to <strong className="font-semibold wrap-anywhere text-ink">{email}</strong>.
        It works for 10 minutes. Not there? Check your spam folder.
      </p>
      {error && <Banner tone="danger">{error}</Banner>}
      <Field
        label="Code"
        name="code"
        autoComplete="one-time-code"
        inputMode="numeric"
        // No maxLength: it would cut a pasted "123 456" short.
        ref={field}
        value={code}
        error={codeError}
        onChange={(event) => setCode(event.target.value.replace(/\D/g, "").slice(0, 6))}
      />
      <div className={large ? "code-buttons" : "flex flex-wrap gap-2"}>
        <Button
          type="submit"
          large={large}
          block={large}
          busy={busy === "confirm"}
          disabled={busy === "again"}
        >
          {submit}
        </Button>
        <Button
          variant={large ? "ghost" : "secondary"}
          large={large}
          block={large}
          data-testid="send-again"
          busy={busy === "again"}
          disabled={wait > 0 || busy === "confirm"}
          onClick={() => void again()}
        >
          {wait > 0 ? `New code in ${wait} s` : "Send a new code"}
        </Button>
        {children}
      </div>
    </form>
  );
}
