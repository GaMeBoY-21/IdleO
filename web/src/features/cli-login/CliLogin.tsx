import { Check } from "lucide-react";
import { useState } from "react";
import { Link, useSearch } from "wouter";
import { ApiError } from "@/api/errors";
import { useApproveCliLogin, useCliLogin } from "@/api/keys";
import { useMe } from "@/api/queries";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { InShape } from "@/components/ui/States";
import { NEVER_BY_KEY, RUN_JOBS, scopeWords } from "@/features/account/key-scopes";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";

/**
 * Where `idleo login` sends you (ADR 0025, shaped like RFC 8628): "Sign in the CLI on this computer?", with the code
 * to compare against the terminal's, Approve and Cancel. Approving hands the waiting CLI a new key; it never goes
 * through this page. A sign-in that has expired or been used says so, and what to do.
 */
export function CliLogin() {
  useTitle("Sign in the command line");
  // Blank until sign-in is restored: a card with only its title would grow when the rest arrives.
  return (
    <RequireAuth fallback={<div className="min-h-dvh" />}>
      <Approval />
    </RequireAuth>
  );
}

function Approval() {
  // Drawn without the app's frame, which is what asks for the account: asked here, so the page reads in the account's
  // language (ADR 0066) on a browser that has never opened the app.
  useMe();
  const code = new URLSearchParams(useSearch()).get("code");
  const login = useCliLogin(code);
  const approve = useApproveCliLogin();
  const [cancelled, setCancelled] = useState(false);

  if (approve.isSuccess) {
    return (
      <SignInFrame
        mark={<Check aria-hidden="true" className="size-8 text-live" strokeWidth={1.75} />}
        title="Command line signed in"
        lede={<span data-testid="approved">You can close this tab. The command line has what it needs.</span>}
      />
    );
  }
  if (cancelled) {
    return (
      <SignInFrame
        title="Not signed in"
        lede={
          <span data-testid="not-approved">
            Nothing was approved. The request expires by itself in a few minutes.
          </span>
        }
      >
        <Link href="/" className={buttonClasses("secondary", true, true)}>
          Back to IdleO
        </Link>
      </SignInFrame>
    );
  }
  if (code === null || code === "") {
    return (
      <SignInFrame
        title="Sign in the command line"
        lede={
          <span data-testid="no-code">
            Run <span className="font-semibold text-ink">idleo login</span> in a terminal and open the link it
            prints.
          </span>
        }
      />
    );
  }
  // Looked up or approved too late: it's over either way, and there's nothing left to approve.
  const over = (error: unknown) =>
    error instanceof ApiError && (error.status === 404 || error.type === "/problems/cli-login-expired");
  if (login.isError || over(approve.error)) {
    const gone = over(approve.error) || over(login.error);
    return (
      <SignInFrame
        title={gone ? "That sign-in has ended" : "We couldn't check that sign-in"}
        lede={
          <span data-testid={gone ? "ended" : "error"}>
            {gone
              ? "It has expired, was already approved, or the code is wrong. Run idleo login again for a new one:"
              : problemMessage(login.error)}
          </span>
        }
      >
        {gone ? (
          <>
            <code
              className="rounded-control border border-hairline bg-surface-1 p-2 text-center"
              translate="no"
            >
              idleo login
            </code>
            <Link href="/" className={buttonClasses("secondary", true, true)}>
              Back to IdleO
            </Link>
          </>
        ) : (
          <Button
            variant="secondary"
            large
            block
            onClick={() => void login.refetch()}
            busy={login.isFetching}
          >
            Try again
          </Button>
        )}
      </SignInFrame>
    );
  }
  // The page is drawn whole while the sign-in is looked up: its code is in the link, so only the device's name is
  // still to come, and nothing moves when it arrives.
  const device = login.data?.deviceName;
  return (
    <SignInFrame
      title="Sign in the command line?"
      lede="A command line is asking to sign in as you. Check that this is the code your terminal shows. If it isn't, don't approve it."
    >
      <div className="flex flex-col gap-6" aria-busy={device === undefined}>
        <div className="flex flex-col items-center gap-2 rounded-card border border-hairline bg-surface-1 p-4 text-center">
          <p
            className="font-mono text-title"
            aria-label="The code to compare"
            data-testid="code"
            translate="no"
          >
            {code.toUpperCase()}
          </p>
          {device === undefined ? (
            <div role="status" aria-label="Loading the sign-in" className="w-1/2">
              <SkeletonLine size="small" width="w-full" />
            </div>
          ) : (
            <p className="max-w-full truncate text-small text-ink-subtle" title={device} data-testid="device">
              On {device}
            </p>
          )}
        </div>
        {/* What it asked for, always as the server has it: an older command line asks for everything a key can do. */}
        <InShape shape={<Allows access="custom" scopes={USUAL} />}>
          {login.data && <Allows access={login.data.access} scopes={login.data.scopes} />}
        </InShape>
        {approve.isError && <Banner tone="danger">{problemMessage(approve.error)}</Banner>}
        <div className="flex flex-col gap-2">
          <Button
            large
            block
            disabled={login.data === undefined}
            why="Waiting for the sign-in request from your terminal."
            busy={approve.isPending}
            onClick={() => login.data && approve.mutate(login.data.id)}
            data-testid="approve"
          >
            Approve
          </Button>
          <Button
            variant="ghost"
            large
            block
            disabled={approve.isPending}
            onClick={() => setCancelled(true)}
            data-testid="cancel"
          >
            Cancel
          </Button>
        </div>
      </div>
    </SignInFrame>
  );
}

/** What `idleo login` asks for (cli/src/commands/login.rs): only for the room its sentence takes before the real one arrives. */
const USUAL = [...RUN_JOBS, "billing:read", "images:write"];

/** What approving lets the command line do, and what no key ever can (ADR 0088). */
function Allows({ access, scopes }: { access: "full" | "custom"; scopes: string[] }) {
  return (
    <div className="flex flex-col gap-2 text-small text-ink-muted" data-testid="allows">
      <p>
        {access === "full"
          ? "Approving lets it do everything a key can do, including messages and your laptops."
          : `Approving lets it: ${scopeWords(scopes)
              .map((words) => words.charAt(0).toLowerCase() + words.slice(1))
              .join("; ")}.`}
      </p>
      <p>{NEVER_BY_KEY}</p>
    </div>
  );
}
