import { useQueryClient } from "@tanstack/react-query";
import { Info, MailCheck, Smartphone } from "lucide-react";
import { useLocation, useSearch } from "wouter";
import { lazy, Suspense, useEffect, useState } from "react";
import { authProvider, signIn, useAuth } from "@/auth";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { LazyEmailForm } from "./LazyEmailForm";
import { GoogleMark } from "./GoogleMark";
import { signInMessage } from "./messages";
import { SignInFrame } from "./SignInFrame";
import { siteLink } from "@/lib/site-links";
import { useTitle } from "@/lib/title";

// The phone form, its countries and the provider's phone code load only once someone picks it (ADR 0068), so the
// sign-in screen's speed budget doesn't carry them.
const PhoneSignIn = lazy(() => import("./PhoneSignIn").then((module) => ({ default: module.PhoneSignIn })));

/**
 * A phone code signs in on the renter app (ADR 0068), never on the admin site; the host site's first-load budget hasn't room
 * for it yet (src/auth/firebase.ts). Written in by the build, so the other sites leave the form out, as does a build with
 * IDLEO_PHONE_SIGN_IN=off (production's pilot, ADR 0070).
 */
const SITE = import.meta.env.IDLEO_WEB_SITE ?? "app";
const PHONE = SITE !== "admin" && import.meta.env.IDLEO_PHONE_SIGN_IN !== "off";

/** The one muted line under the title: what this site is for. */
function Lede() {
  return SITE === "host" ? (
    <>Earn from your laptop&apos;s idle GPU.</>
  ) : SITE === "admin" ? (
    <>The admin console.</>
  ) : (
    <>Rent a GPU by the minute.</>
  );
}

/**
 * Sign in with Google, with a link sent by email (ADR 0009), or with a code texted to a phone (ADR 0068). The email
 * link's primary button is the one next step; Google keeps Google's own button style.
 */
export function SignIn() {
  const auth = useAuth();
  const [, navigate] = useLocation();
  const client = useQueryClient();
  const search = new URLSearchParams(useSearch());
  const next = search.get("next");
  // "Get started" on the website arrives with start=1: a new person, so the screen says so.
  const start = search.get("start") === "1";
  useTitle("Sign in");
  const [error, setError] = useState<string | null>(null);
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [google, setGoogle] = useState(false);
  const [phone, setPhone] = useState(false);

  // Already signed in (or just signed in with Google): on to the app.
  useEffect(() => {
    if (auth.status === "signed-in") {
      void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }));
    }
  }, [auth.status, client, next, navigate]);

  const withGoogle = async () => {
    setError(null);
    setGoogle(true);
    try {
      await signIn.withGoogle();
    } catch (failure) {
      setError(signInMessage(failure));
      setGoogle(false);
    }
  };

  if (sentTo) {
    return (
      <SignInFrame title="Check your email" plain back>
        <div className="flex flex-col items-center gap-4 text-center">
          <MailCheck aria-hidden="true" className="size-8 text-live" strokeWidth={1.75} />
          <p className="text-body">
            We sent a sign-in link to <strong className="font-semibold break-all">{sentTo}</strong>.
          </p>
          <p className="text-small text-ink-subtle">
            Open it on this device or another one. It works once, within an hour. If it hasn&apos;t arrived in
            a minute, check your spam folder.
          </p>
          <Button variant="secondary" large block onClick={() => setSentTo(null)}>
            Use a different email
          </Button>
        </div>
      </SignInFrame>
    );
  }

  return (
    <SignInFrame title={start ? "Create your account" : "Sign in"} lede={<Lede />} plain back>
      <div className="flex flex-col gap-6">
        {search.get("check") === "email" && (
          <Banner tone="warning">
            This account&apos;s phone number hadn&apos;t signed in for a while, so it may have a new owner.
            Continue with a link to your email to get back in, then add your number again in Account.
          </Banner>
        )}
        {search.get("check") === "refused" && (
          <Banner tone="warning">
            This phone number can&apos;t sign in to the account it reached: support found it isn&apos;t that
            account&apos;s number any more. If the account is yours, use its other way in.
          </Banner>
        )}
        {search.get("expired") && (
          <Banner tone="warning" testId="expired">
            Your sign-in has expired. Sign in again to carry on.
          </Banner>
        )}
        {error && <Banner tone="danger">{error}</Banner>}
        <Button
          variant="secondary"
          large
          block
          data-testid="google"
          busy={google}
          onClick={() => void withGoogle()}
        >
          {!google && <GoogleMark />}
          Continue with Google
        </Button>
        <div className="flex items-center gap-2 text-caption text-ink-subtle" aria-hidden="true">
          <span className="h-px flex-1 bg-hairline" />
          or
          <span className="h-px flex-1 bg-hairline" />
        </div>
        {phone ? (
          <>
            <Suspense
              fallback={<div className="min-h-48" role="status" aria-label="Loading phone sign-in" />}
            >
              <PhoneSignIn />
            </Suspense>
            <Button variant="secondary" large block onClick={() => setPhone(false)}>
              Use email instead
            </Button>
          </>
        ) : (
          <>
            <LazyEmailForm
              label="Email"
              submit="Email me a sign-in link"
              onSubmit={async ({ email }) => {
                setError(null);
                try {
                  const result = await signIn.withEmailLink(email);
                  if (result.kind === "sent") {
                    setSentTo(email);
                  }
                } catch (failure) {
                  setError(signInMessage(failure));
                }
              }}
            />
            {PHONE && (
              <Button variant="secondary" large block onClick={() => setPhone(true)}>
                <Smartphone aria-hidden="true" className="size-4" strokeWidth={1.75} />
                Use a phone number
              </Button>
            )}
          </>
        )}
        <p className="text-center text-caption text-ink-subtle">
          By continuing you agree to the{" "}
          <a href={siteLink("/terms/")} className="underline">
            terms
          </a>{" "}
          and have read the{" "}
          <a href={siteLink("/privacy/")} className="underline">
            privacy notice
          </a>
          .
        </p>
        {/* A development build's sign-in server: one quiet line, never in a deployed build. */}
        {authProvider === "oidc-mock" && (
          <p className="flex items-center justify-center gap-1 text-caption text-ink-tertiary">
            <Info aria-hidden="true" className="size-3.5 shrink-0" strokeWidth={1.75} />
            Local sign-in: any @example.com address works, and no email is sent.
          </p>
        )}
      </div>
    </SignInFrame>
  );
}
