import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Link, useLocation, useSearch } from "wouter";
import { useMe } from "@/api/queries";
import { useAuth } from "@/auth";
import { brand } from "@/brand/brand";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { safeNext } from "@/features/steps";
import { forgetInvite, takeInviteFromLink } from "@/lib/invite";
import { problemMessage } from "@/lib/problems";
import { nav } from "@site/site";

/**
 * Where an invite's link leads (ADR 0083): who IdleO is, in a line, and one way on, to signing in as a new person. The code
 * is taken out of the address at once and kept on this device, so it's used by itself after sign-in, the Terms and the
 * username, and nobody types it. Someone already in is told so, and the code isn't spent.
 */
export function Join() {
  const [code, setCode] = useState(takeInviteFromLink);
  const auth = useAuth();

  // A second link opened in the same tab changes only what's after the #, which loads nothing.
  useEffect(() => {
    const again = () => setCode(takeInviteFromLink());
    window.addEventListener("hashchange", again);
    return () => window.removeEventListener("hashchange", again);
  }, []);

  if (auth.status === "signed-in") {
    return <SignedIn />;
  }
  // While sign-in is being restored the invitation shows already, as the built page has it: most who come are new.
  return code === null && auth.status === "signed-out" ? (
    <SignInFrame title="This invite link isn't complete">
      <p className="text-body text-ink-subtle">
        Part of it is missing. Open the link again from the message you were sent, or ask the person who
        invited you for a new one.
      </p>
      <Link href="/sign-in/" className={buttonClasses("secondary", true, true)}>
        Sign in without it
      </Link>
    </SignInFrame>
  ) : (
    <SignInFrame
      title={`You're invited to ${brand.name}`}
      lede="Rent a GPU by the minute, or earn from your own when it's idle."
    >
      <Link href="/sign-in/?start=1" data-testid="join" className={buttonClasses("primary", true, true)}>
        Create your account
      </Link>
      <p className="text-small text-ink-subtle">
        Your invite is used by itself once you&apos;ve signed in. Sign in with this browser, within a day.
      </p>
    </SignInFrame>
  );
}

/** Signed in already: on to the step they're at, or told they're in and the code left for someone else. */
function SignedIn() {
  const me = useMe();
  const client = useQueryClient();
  const [, navigate] = useLocation();
  const next = safeNext(new URLSearchParams(useSearch()).get("next"));
  const status = me.data?.status;
  // This site's side is still to be unlocked: its own page takes the code (ADR 0058).
  const locked = status === "active" && !me.data?.unlocked.includes(nav.side);
  const ready = me.data !== undefined && me.data.notices.accepted && me.data.username != null;
  const isIn = ready && status === "active" && !locked;

  useEffect(() => {
    if (isIn) {
      forgetInvite();
    } else if (ready && locked) {
      navigate("/", { replace: true });
    } else if (me.data) {
      void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isIn, ready, locked, me.data?.id]);

  if (me.isError) {
    return (
      <SignInFrame title="We couldn't check your account">
        <Banner tone="danger">{problemMessage(me.error)}</Banner>
        <Button variant="secondary" block large busy={me.isFetching} onClick={() => void me.refetch()}>
          Try again
        </Button>
      </SignInFrame>
    );
  }
  return isIn ? (
    <SignInFrame title="You're already in">
      <p className="text-body text-ink-subtle" data-testid="already-in">
        Your account doesn&apos;t need another invite, so opening this link used nothing up.
      </p>
      <Button block large onClick={() => navigate(next, { replace: true })}>
        Carry on
      </Button>
    </SignInFrame>
  ) : (
    <SignInFrame title="Opening your invite">
      <div className="flex flex-col gap-4" role="status" aria-label="Loading">
        <Skeleton className="h-6 w-3/4" />
        <Skeleton className="h-touch w-full" />
      </div>
    </SignInFrame>
  );
}
