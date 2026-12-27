import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { useLocation, useSearch } from "wouter";
import { useMe } from "@/api/queries";
import { normalised, SHORTEST, useChooseUsername, useUsernameCheck } from "@/api/usernames";
import { useAuth } from "@/auth";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { SignedInAs } from "@/features/sign-in/SignedInAs";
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
    <SignInFrame
      title="Choose a username"
      lede="This is how you appear in messages, as @username. Others you rent with will see this, so don't use your real name."
    >
      {me.isPending ? (
        <div className="flex flex-col gap-4" role="status" aria-label="Loading">
          <Skeleton className="mt-6 h-10 pointer-coarse:h-touch w-full" />
          <Skeleton className="h-10 pointer-coarse:h-touch w-full" />
        </div>
      ) : (
        <form
          noValidate
          className="flex flex-col gap-4"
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
            large
            block
            data-testid="use-this-username"
            busy={choose.isPending}
            disabled={check.answer !== undefined && check.answer.status !== "available"}
          >
            Use this username
          </Button>
        </form>
      )}
      <SignedInAs email={email} />
    </SignInFrame>
  );
}
