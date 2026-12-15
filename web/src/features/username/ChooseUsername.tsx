import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { useLocation, useSearch } from "wouter";
import { useMe } from "@/api/queries";
import { normalised, SHORTEST, useChooseUsername, useUsernameCheck } from "@/api/usernames";
import { signOut, useAuth } from "@/auth";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";
import { UsernameField } from "./UsernameField";

/**
 * The step after a first sign-in (ADR 0077): the account chooses the one name others it rents with will see. Nothing else
 * opens until it has one, so an account that already has a name is sent straight on and the page is never a dead end.
 */
export function ChooseUsername() {
  useTitle("Choose a username");
  return (
    <RequireAuth fallback={<div className="min-h-dvh" />}>
      <UsernameStep />
    </RequireAuth>
  );
}

function UsernameStep() {
  const auth = useAuth();
  const client = useQueryClient();
  const [, navigate] = useLocation();
  const next = new URLSearchParams(useSearch()).get("next");
  const me = useMe();
  const email = auth.status === "signed-in" ? auth.user.email : null;
  const [typed, setTyped] = useState("");
  const check = useUsernameCheck(typed);
  const choose = useChooseUsername();
  const field = useRef<HTMLInputElement>(null);

  const leave = () => void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }));

  // Already named (a bookmark, the back button, or the name just chosen): there's nothing to choose.
  useEffect(() => {
    if (me.data?.username) {
      leave();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [me.data?.username]);

  useEffect(() => {
    if (!me.isPending) {
      field.current?.focus();
    }
  }, [me.isPending]);

  const name = normalised(typed);
  const refused = choose.isError ? problemMessage(choose.error) : undefined;

  return (
    <SignInFrame title="Choose a username">
      <p className="mb-2 text-body text-ink-subtle">This is how you appear in messages, as @username.</p>
      <p className="mb-8 text-small text-ink-subtle">
        Others you rent with will see this. Don&apos;t use your real name.
      </p>
      {me.isPending ? (
        <div className="flex flex-col gap-2" role="status" aria-label="Loading">
          <Skeleton className="h-control pointer-coarse:h-touch w-full" />
          <div className="h-4.5" />
          <Skeleton className="h-10 pointer-coarse:h-touch w-full" />
        </div>
      ) : (
        <form
          noValidate
          className="flex flex-col gap-6"
          onSubmit={(event) => {
            event.preventDefault();
            if (name.length < SHORTEST || choose.isPending) {
              field.current?.focus();
              return;
            }
            choose.mutate(name);
          }}
        >
          <UsernameField
            ref={field}
            value={typed}
            onChange={(value) => {
              setTyped(value);
              choose.reset();
            }}
            answer={check.answer}
            checking={check.checking}
            error={check.error}
            refused={refused}
          />
          <Button
            type="submit"
            data-testid="use-this-username"
            busy={choose.isPending}
            disabled={check.answer !== undefined && check.answer.status !== "available"}
          >
            Use this username
          </Button>
        </form>
      )}
      <p className="mt-6 text-caption text-ink-subtle">
        {email ? `Signed in as ${email}. ` : ""}
        <button type="button" className="min-h-touch underline" onClick={() => void signOut()}>
          Sign out
        </button>
      </p>
    </SignInFrame>
  );
}
