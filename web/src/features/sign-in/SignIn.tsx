import { useQueryClient } from "@tanstack/react-query";
import { Info, Smartphone } from "lucide-react";
import { Link, useLocation, useSearch } from "wouter";
import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { askForEmailCode, type EmailCodeAsked } from "@/api/ways-in";
import { authProvider, signIn, useAuth } from "@/auth";
import { emailSignIn } from "@/auth/email";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { codeMessage } from "./code-messages";
import { LazyEmailForm } from "./LazyEmailForm";
import { GoogleMark } from "./GoogleMark";
import { signInMessage } from "./messages";
import { asksForPassword, rememberCodeFor, type CodeFor } from "./password-step";
import { SignInFrame } from "./SignInFrame";
import { siteLink } from "@/lib/site-links";
import { useTitle } from "@/lib/title";

// The phone form, its countries and the provider's phone code load only once someone picks it (ADR 0068), so the
// sign-in screen's speed budget doesn't carry them.
const PhoneSignIn = lazy(() => import("./PhoneSignIn").then((module) => ({ default: module.PhoneSignIn })));
const CodeForm = lazy(() => import("./CodeForm").then((module) => ({ default: module.CodeForm })));
const ChoosePassword = lazy(() =>
  import("./ChoosePassword").then((module) => ({ default: module.ChoosePassword })),
);

/**
 * A phone code signs in on the renter app (ADR 0068), never on the admin site; the host site's first-load budget hasn't room
 * for it yet (src/auth/firebase.ts). Written in by the build, so the other sites leave the form out, as does a build with
 * IDLEO_PHONE_SIGN_IN=off (production's pilot, ADR 0070).
 */
const SITE = import.meta.env.IDLEO_WEB_SITE ?? "app";
const PHONE = SITE !== "admin" && import.meta.env.IDLEO_PHONE_SIGN_IN !== "off";
/** A password signs in (ADR 0084) everywhere but the admin site, and where the build has them on. */
const PASSWORDS = SITE !== "admin" && import.meta.env.IDLEO_PASSWORD_SIGN_IN !== "off";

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

const TITLES: Record<CodeFor, string> = {
  create: "Create your account",
  forgot: "Get back in",
  "sign-in": "Sign in",
};

/**
 * Sign in with Google, with an email and a password, with a code sent by email (ADR 0084), or with a code texted to a phone
 * (ADR 0068). Making an account and a forgotten password are the code too, with "Choose a password" after it. The form's
 * primary button is the one next step; Google keeps Google's own button style.
 */
export function SignIn() {
  const auth = useAuth();
  const [, navigate] = useLocation();
  const client = useQueryClient();
  const search = new URLSearchParams(useSearch());
  const next = search.get("next");
  // "Get started" on the website arrives with start=1: a new person, so the screen says so.
  const start = search.get("start") === "1";
  // A number that may have a new owner: only a code to the account's email settles it, so nothing else is offered
  // (ADR 0068).
  const check = search.get("check");
  const [error, setError] = useState<string | null>(null);
  const [google, setGoogle] = useState(false);
  const [phone, setPhone] = useState(false);
  // What the person picked over the screen's own first offer: a code, or that they forgot their password.
  const [picked, setPicked] = useState<"sign-in" | "forgot" | null>(null);
  const [typed, setTyped] = useState("");
  const [sent, setSent] = useState<{ email: string; asked: EmailCodeAsked } | null>(null);
  const [choosing, setChoosing] = useState(false);
  const arrived = useRef(false);

  const codeFor: CodeFor = picked ?? (start ? "create" : "sign-in");
  const password = PASSWORDS && picked === null && !start && check !== "email";
  useTitle(TITLES[codeFor]);

  // Already signed in (or just signed in here): a password first, when one is asked for, then on to the app.
  useEffect(() => {
    if (auth.status !== "signed-in" || arrived.current) {
      return;
    }
    arrived.current = true;
    void asksForPassword(client)
      .catch(() => false)
      .then(async (asks) =>
        asks ? setChoosing(true) : navigate(await destinationAfterSignIn(client, next), { replace: true }),
      );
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

  const sendCode = async (email: string) => {
    setError(null);
    setTyped(email);
    try {
      setSent({ email, asked: await askForEmailCode(email) });
    } catch (failure) {
      setError(codeMessage(failure));
    }
  };

  const withPassword = async (email: string, secret: string) => {
    setError(null);
    setTyped(email);
    try {
      await emailSignIn.withPassword(email, secret);
    } catch (failure) {
      setError(signInMessage(failure));
    }
  };

  const pick = (what: "sign-in" | "forgot" | null) => {
    setError(null);
    setPicked(what);
  };

  if (choosing) {
    return (
      <Suspense fallback={<SignInFrame title="Choose a password" plain children={null} />}>
        <ChoosePassword
          onDone={() =>
            void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }))
          }
        />
      </Suspense>
    );
  }

  if (sent) {
    return (
      <SignInFrame title="Check your email" plain back>
        <Suspense fallback={<div className="min-h-64" role="status" aria-label="Loading the code's form" />}>
          <CodeForm
            email={sent.email}
            asked={sent.asked}
            submit={codeFor === "create" ? "Continue" : "Sign in"}
            large
            onConfirmed={async (linkCode) => {
              rememberCodeFor(codeFor);
              try {
                await emailSignIn.withCode(sent.email, linkCode);
              } catch (failure) {
                rememberCodeFor(null);
                throw failure;
              }
            }}
          >
            <Button variant="ghost" large block onClick={() => setSent(null)}>
              Use a different email
            </Button>
          </CodeForm>
        </Suspense>
      </SignInFrame>
    );
  }

  const nextPart = next === null ? "" : `next=${encodeURIComponent(next)}`;
  return (
    <SignInFrame
      title={TITLES[codeFor]}
      lede={
        codeFor === "forgot" ? <>We&apos;ll email you a code. Then you choose a new password.</> : <Lede />
      }
      plain
      back
    >
      <div className="flex flex-col gap-6">
        {check === "email" && (
          <Banner tone="warning">
            That number hadn&apos;t signed in for a while, so it may have a new owner. Continue with a code
            sent to your email.
          </Banner>
        )}
        {check === "refused" && (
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
        {codeFor !== "forgot" && check !== "email" && (
          <>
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
          </>
        )}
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
          <div className="flex flex-col gap-2">
            {password ? (
              <LazyEmailForm
                key="password"
                label="Email"
                submit="Sign in"
                defaultEmail={typed}
                onSubmit={({ email, password: secret }) => withPassword(email, secret ?? "")}
                onForgot={(email) => {
                  setTyped(email);
                  pick("forgot");
                }}
                onInstead={async (email) => {
                  if (email === undefined) {
                    pick("sign-in");
                  } else {
                    await sendCode(email);
                  }
                }}
              />
            ) : (
              <LazyEmailForm
                key="code"
                label="Email"
                submit="Email me a code"
                defaultEmail={typed}
                onSubmit={({ email }) => sendCode(email)}
              />
            )}
            {picked !== null && (
              <Button variant="ghost" large block onClick={() => pick(null)}>
                Use a password instead
              </Button>
            )}
            {PHONE && codeFor !== "forgot" && check !== "email" && (
              <Button variant="secondary" large block onClick={() => setPhone(true)}>
                <Smartphone aria-hidden="true" className="size-4" strokeWidth={1.75} />
                Use a phone number
              </Button>
            )}
          </div>
        )}
        {PASSWORDS && check !== "email" && (
          <p className="text-center text-small text-ink-muted">
            {start ? "Already have an account? " : "New here? "}
            <Link
              href={
                start
                  ? `/sign-in/${nextPart && `?${nextPart}`}`
                  : `/sign-in/?start=1${nextPart && `&${nextPart}`}`
              }
              className="underline"
              data-testid="other-start"
              onClick={() => pick(null)}
            >
              {start ? "Sign in" : "Create your account"}
            </Link>
          </p>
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
            Local sign-in: any @example.com address works, and its codes arrive in Mailpit.
          </p>
        )}
      </div>
    </SignInFrame>
  );
}
