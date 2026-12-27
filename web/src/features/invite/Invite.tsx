import { useQueryClient } from "@tanstack/react-query";
import { useEffect } from "react";
import { useLocation, useSearch } from "wouter";
import { useMe } from "@/api/queries";
import { useAuth } from "@/auth";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { Skeleton } from "@/components/ui/Skeleton";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { SignedInAs } from "@/features/sign-in/SignedInAs";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { CodeForm } from "./CodeForm";
import { useTitle } from "@/lib/title";

/**
 * The step after a first sign-in while access is by invitation (ADR 0024): one field for the code, typed in groups,
 * and one way on. An account that already has its code is sent on, so the page is never a dead end.
 */
export function Invite() {
  useTitle("Invite code");
  // Blank until sign-in is restored: a card with only its title would grow when the rest arrives.
  return (
    <RequireAuth fallback={<div className="min-h-dvh" />}>
      <InviteStep />
    </RequireAuth>
  );
}

function InviteStep() {
  const auth = useAuth();
  const client = useQueryClient();
  const [, navigate] = useLocation();
  const next = new URLSearchParams(useSearch()).get("next");
  const me = useMe();
  const email = auth.status === "signed-in" ? auth.user.email : null;

  const leave = () => void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }));

  // Already active (a bookmark, or the back button): nothing to enter.
  useEffect(() => {
    if (me.data && me.data.status !== "waiting") {
      leave();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [me.data?.status]);

  return (
    <SignInFrame
      title="Enter your invite code"
      lede="IdleO is open by invitation for now. Enter the code you were given to carry on."
    >
      {me.isPending ? (
        <div className="flex flex-col gap-4" role="status" aria-label="Loading">
          <Skeleton className="mt-6 h-10 pointer-coarse:h-touch w-full" />
          <Skeleton className="h-10 pointer-coarse:h-touch w-full" />
        </div>
      ) : (
        <CodeForm onDone={leave} />
      )}
      <p className="text-center text-small text-balance text-ink-subtle">
        Were you sent a link? Open it again in this browser. Without a link or a code, ask the person who
        invited you.
      </p>
      <SignedInAs email={email} />
    </SignInFrame>
  );
}
