import { useState } from "react";
import type { Me } from "@/api/account";
import { ApiError } from "@/api/errors";
import { askForEmailCode, removePassword, useRefreshMe, type EmailCodeAsked } from "@/api/ways-in";
import { AuthError } from "@/auth";
import { waysIn } from "@/auth/ways-in";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { CodeForm } from "@/features/sign-in/CodeForm";
import { codeMessage } from "@/features/sign-in/code-messages";
import { NewPasswordForm, setPassword } from "@/features/sign-in/NewPasswordForm";
import { signInMessage } from "@/features/sign-in/messages";
import { problemMessage } from "@/lib/problems";
import { toast } from "@/lib/toast";
import { ROW } from "./NameRow";
import { EDITS } from "./WaysInParts";

/** The sign-in is too old for this change: a code to the account's email makes it fresh, without leaving the page. */
const needsFresh = (failure: unknown): boolean =>
  (failure instanceof AuthError && failure.code === "sign-in-again") ||
  (failure instanceof ApiError && failure.type === "/problems/fresh-sign-in-required");

const say = (failure: unknown): string =>
  (failure instanceof AuthError ? signInMessage(failure) : problemMessage(failure)) ?? "";

type Step =
  | { kind: "closed" }
  | { kind: "typing" }
  | { kind: "code"; asked: EmailCodeAsked; then: () => Promise<void> };

/**
 * The account's password (ADR 0084): set one, change it or remove it. Each needs a recent sign-in, ends the other ones and
 * tells the person by email. The email's code signs in with or without one.
 */
export function PasswordRow({ me, email, held }: { me: Me; email: string; held: boolean }) {
  const refreshMe = useRefreshMe();
  const [step, setStep] = useState<Step>({ kind: "closed" });
  const [error, setError] = useState<string | null>(null);
  const [removing, setRemoving] = useState(false);
  const has = me.signIn.password;

  /** Does it, or first asks for a code when the sign-in is too old, then does it. */
  const orWithCode = async (action: () => Promise<void>) => {
    try {
      await action();
    } catch (failure) {
      if (!needsFresh(failure)) {
        throw failure;
      }
      try {
        setStep({ kind: "code", asked: await askForEmailCode(email), then: action });
      } catch (refused) {
        setStep({ kind: "closed" });
        setError(codeMessage(refused));
      }
    }
  };

  const done = async (message: string) => {
    setStep({ kind: "closed" });
    await refreshMe();
    toast({ message });
  };

  const save = async (password: string) => {
    await setPassword(password);
    await done(has ? "Password changed. Every other device was signed out." : "Password set.");
  };

  const remove = async () => {
    setError(null);
    setRemoving(true);
    try {
      await orWithCode(async () => {
        await removePassword();
        await waysIn.passwordRemoved();
        await done("Password removed. Every other device was signed out.");
      });
    } catch (failure) {
      setError(say(failure));
    } finally {
      setRemoving(false);
    }
  };

  const cancel = (
    <Button variant="ghost" onClick={() => setStep({ kind: "closed" })}>
      Cancel
    </Button>
  );

  return (
    <div data-way="password" data-has={has || undefined}>
      <div className={ROW}>
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="text-button text-ink">Password</p>
          <p className="text-small text-ink-muted">{has ? "Set" : "Not set"}</p>
        </div>
        {EDITS && step.kind === "closed" && (
          <div className="flex shrink-0 gap-2">
            <Button
              variant="secondary"
              data-testid="set-password"
              disabled={held || removing}
              onClick={() => {
                setError(null);
                setStep({ kind: "typing" });
              }}
            >
              {has ? "Change" : "Set"}
            </Button>
            {has && (
              <Button
                variant="secondary"
                data-testid="remove-password"
                disabled={held}
                busy={removing}
                onClick={() => void remove()}
              >
                Remove
              </Button>
            )}
          </div>
        )}
      </div>
      {error && (
        <div className="pb-4">
          <Banner tone="danger">{error}</Banner>
        </div>
      )}
      {step.kind === "typing" && (
        <div className="pb-4">
          <NewPasswordForm
            email={email}
            username={me.username ?? null}
            submit={has ? "Change password" : "Set password"}
            save={(password) => orWithCode(() => save(password))}
            say={say}
          >
            {cancel}
          </NewPasswordForm>
        </div>
      )}
      {step.kind === "code" && (
        <div className="flex flex-col gap-2 pb-4">
          <p className="text-body">You signed in a while ago, so first make sure it&apos;s you.</p>
          <CodeForm
            email={email}
            asked={step.asked}
            submit="Confirm"
            onConfirmed={async (linkCode) => {
              await waysIn.confirmEmail(email, linkCode);
              await step.then();
            }}
          >
            {cancel}
          </CodeForm>
        </div>
      )}
    </div>
  );
}
