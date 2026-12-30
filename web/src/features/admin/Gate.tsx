import { useQuery, useQueryClient } from "@tanstack/react-query";
import { lazy, Suspense, type ReactNode, useEffect, useState, useSyncExternalStore } from "react";
import { PageTitle } from "@/components/ui/Headers";
import { Wordmark } from "@/brand/Wordmark";
import { data } from "@/api/client";
import { ApiError } from "@/api/errors";
import { useMe } from "@/api/queries";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { NotFound } from "@/pages/NotFound";
import { useTitle } from "@/lib/title";
import { ErrorState } from "./ui";
import { Problem } from "./ui";
import { ADMIN, adminApi, adminSession, whenNotFound } from "./api";
import { CodeField } from "./CodeField";
import { PermissionsProvider } from "./permissions";
import { isRecoveryCode, isTotp, recoveryDigits, totpDigits } from "./rules";
import { StepUp } from "./StepUp";
import { passkeysAvailable, signWithPasskey } from "@/lib/webauthn";

// Its library is only for setting up an authenticator, which an admin does once: not in the console's first load.
const QrCode = lazy(() => import("./QrCode").then((module) => ({ default: module.QrCode })));

/** Where the admin stands, asked with whatever admin session this page holds. */
export const sessionKey = [ADMIN, "session"] as const;

export function useAdminToken(): string | null {
  return useSyncExternalStore(adminSession.subscribe, adminSession.token, () => null);
}

/**
 * The console's front door (ADR 0027). Anyone who isn't an admin gets the same "can't find that page" as any wrong
 * address, because the server answers them 404. An admin sets up their authenticator once, then gives a code from it
 * (or a recovery code) to start an admin session, which lives only in this page's memory.
 */
export function Gate({ children }: { children: ReactNode }) {
  const token = useAdminToken();
  const client = useQueryClient();
  // Times and words on every page are the admin's own (ADR 0066): their account says which.
  useMe();
  useEffect(() => whenNotFound(() => void client.invalidateQueries({ queryKey: sessionKey })), [client]);
  const status = useQuery({
    queryKey: [...sessionKey, token !== null],
    queryFn: () => data(adminApi.GET("/admin/v1/session")),
    staleTime: 60_000,
  });
  if (status.isPending) {
    return <GateSkeleton />;
  }
  if (status.error instanceof ApiError && status.error.status === 404) {
    return <NotFound />;
  }
  if (status.data === undefined) {
    return (
      <GateFrame title="Admin" step="error">
        <ErrorState
          error={status.error}
          what="the admin console"
          onRetry={() => void status.refetch()}
          retrying={status.isFetching}
        />
      </GateFrame>
    );
  }
  if (!status.data.enrolled) {
    return <Enrol />;
  }
  if (!status.data.active) {
    return <Check passkeys={status.data.passkeys} />;
  }
  return (
    <PermissionsProvider permissions={status.data.permissions}>
      <StepUp passkeys={status.data.passkeys} />
      {children}
    </PermissionsProvider>
  );
}

function GateFrame({
  title,
  step,
  children,
}: {
  title: string;
  /** Where the way in is, for tests and tools: enrol, recovery-codes, sign-in or error. */
  step: string;
  children: ReactNode;
}) {
  useTitle(`${title} · Admin`);
  return (
    <main
      className="mx-auto flex min-h-dvh max-w-narrow flex-col justify-center gap-6 px-4 py-12"
      data-step={step}
    >
      {/* The console's mark over a card, as a staff sign-in is: whose console this is, then the one step. */}
      <div className="flex items-center gap-2">
        <Wordmark className="text-section" />
        <span className="rounded-full border border-hairline-strong px-2 text-caption text-ink-subtle">
          Admin
        </span>
      </div>
      <div className="flex flex-col gap-6 rounded-panel border border-hairline bg-surface-1 p-6">
        <PageTitle variant="dense">{title}</PageTitle>
        {children}
      </div>
    </main>
  );
}

function GateSkeleton() {
  return (
    <main className="mx-auto flex min-h-dvh max-w-narrow flex-col justify-center gap-6 px-4 py-12">
      <div role="status" aria-label="Loading the admin console" className="flex flex-col gap-6">
        <Skeleton className="h-8.5 w-48" />
        <Skeleton className="h-control pointer-coarse:h-touch w-full" />
        <Skeleton className="h-control pointer-coarse:h-touch w-32" />
      </div>
    </main>
  );
}

/** Starts the admin session the server just gave, and opens the console. */
function useStart() {
  const client = useQueryClient();
  return (token: string) => {
    adminSession.set(token);
    void client.invalidateQueries({ queryKey: sessionKey });
  };
}

/**
 * Setting up the authenticator, at an admin's first visit: the secret once, as a QR code and as text, confirmed with
 * a code from it; then the ten recovery codes, once, before the console opens.
 */
function Enrol() {
  const start = useStart();
  const secret = useQuery({
    queryKey: [ADMIN, "second-factor"],
    queryFn: () => data(adminApi.POST("/admin/v1/second-factor")),
    staleTime: Infinity,
    gcTime: 0,
    retry: false,
  });
  const [code, setCode] = useState("");
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [saved, setSaved] = useState<{ token: string; recoveryCodes: string[] } | null>(null);

  if (saved !== null) {
    return (
      <GateFrame title="Save your recovery codes" step="recovery-codes">
        <p className="text-small text-ink-subtle">
          Each works once if you lose your phone. Copy them now: you won&apos;t see them again.
        </p>
        <ol
          className="tabular grid grid-cols-2 gap-2 rounded-card border border-hairline bg-surface-1 p-4 text-body"
          aria-label="Recovery codes"
          data-testid="recovery-codes"
        >
          {saved.recoveryCodes.map((recovery) => (
            <li key={recovery}>{recovery}</li>
          ))}
        </ol>
        <Button large block onClick={() => start(saved.token)} data-testid="saved">
          I&apos;ve saved them
        </Button>
      </GateFrame>
    );
  }

  const confirm = async () => {
    setTouched(true);
    if (!isTotp(code)) {
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const confirmed = await data(
        adminApi.POST("/admin/v1/second-factor/confirm", { body: { totp: totpDigits(code) } }),
      );
      setSaved({ token: confirmed.token, recoveryCodes: confirmed.recoveryCodes });
    } catch (failed) {
      setError(failed);
      setCode("");
    } finally {
      setBusy(false);
    }
  };

  return (
    <GateFrame title="Set up your authenticator" step="enrol">
      <p className="text-small text-ink-subtle">Scan this with an authenticator app, then type its code.</p>
      {secret.data ? (
        <div className="flex flex-col items-start gap-2">
          {/* Held at its size while its chunk loads. */}
          <Suspense fallback={<div className="size-56" />}>
            <QrCode value={secret.data.otpauthUri} label="QR code of your authenticator secret" />
          </Suspense>
          <p className="text-caption text-ink-subtle">Or type this secret into the app:</p>
          <p data-testid="secret" className="tabular text-small font-medium break-all">
            {secret.data.secret}
          </p>
        </div>
      ) : secret.isPending ? (
        <Skeleton className="size-56" />
      ) : (
        <ErrorState
          error={secret.error}
          what="your authenticator secret"
          onRetry={() => void secret.refetch()}
          retrying={secret.isFetching}
        />
      )}
      <form
        className="flex flex-col gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          void confirm();
        }}
      >
        <CodeField
          kind="totp"
          value={code}
          onChange={setCode}
          error={touched && !isTotp(code) ? "Type the 6 digits your app shows." : null}
        />
        <Problem error={error} />
        <Button
          data-testid="check-the-code"
          type="submit"
          large
          block
          busy={busy}
          disabled={secret.data === undefined}
        >
          Check the code
        </Button>
      </form>
    </GateFrame>
  );
}

/**
 * What starts an admin session (ADR 0051): a passkey first, for an admin with one on a browser that can use it; a code
 * from the authenticator, or a recovery code, as the fallback.
 */
function Check({ passkeys }: { passkeys: number }) {
  const start = useStart();
  const [usePasskey, setUsePasskey] = useState(passkeys > 0 && passkeysAvailable());
  const [kind, setKind] = useState<"totp" | "recovery">("totp");
  const [code, setCode] = useState("");
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const valid = kind === "totp" ? isTotp(code) : isRecoveryCode(code);

  const submit = async () => {
    setTouched(true);
    if (!valid) {
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const body = kind === "totp" ? { totp: totpDigits(code) } : { recoveryCode: recoveryDigits(code) };
      const session = await data(adminApi.POST("/admin/v1/session", { body }));
      start(session.token);
    } catch (failed) {
      setError(failed);
      setCode("");
    } finally {
      setBusy(false);
    }
  };

  const signInWithPasskey = async () => {
    setBusy(true);
    setError(null);
    try {
      const options = await data(adminApi.POST("/admin/v1/session/passkey-options"));
      const passkey = await signWithPasskey(options);
      const session = await data(adminApi.POST("/admin/v1/session", { body: { passkey } }));
      start(session.token);
    } catch (failed) {
      setError(failed);
    } finally {
      setBusy(false);
    }
  };

  if (usePasskey) {
    return (
      <GateFrame title="Admin sign-in" step="sign-in">
        <Problem error={error} />
        <Button data-testid="use-my-passkey" large block busy={busy} onClick={() => void signInWithPasskey()}>
          Use my passkey
        </Button>
        <Button data-testid="use-a-code" variant="quiet" onClick={() => setUsePasskey(false)}>
          Use a code instead
        </Button>
      </GateFrame>
    );
  }

  return (
    <GateFrame title="Admin sign-in" step="sign-in">
      <form
        className="flex flex-col gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <CodeField
          kind={kind}
          value={code}
          onChange={setCode}
          error={
            touched && !valid
              ? kind === "totp"
                ? "Type the 6 digits your app shows."
                : "A recovery code is 10 letters and digits."
              : null
          }
        />
        <Problem error={error} />
        <Button data-testid="sign-in" type="submit" large block busy={busy}>
          Sign in
        </Button>
        <Button
          variant="quiet"
          data-testid="other-kind"
          onClick={() => {
            setKind(kind === "totp" ? "recovery" : "totp");
            setCode("");
            setTouched(false);
            setError(null);
          }}
        >
          {kind === "totp" ? "Use a recovery code instead" : "Use a code from your app"}
        </Button>
      </form>
    </GateFrame>
  );
}
