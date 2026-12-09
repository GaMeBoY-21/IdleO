import { useEffect, useRef, useState } from "react";
import { useLocation, useSearch } from "wouter";
import { ApiError } from "@/api/errors";
import { useCheckOnboarding, useStartOnboarding, type PayoutDetails } from "@/api/payouts";
import { signOut } from "@/auth";
import { ConfirmWithPasskey } from "@/features/account/ConfirmWithPasskey";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { SectionHeader } from "@/components/ui/Headers";
import { Tile } from "@/components/ui/Tile";
import { problemMessage } from "@/lib/problems";
import { HOST_PATHS } from "@/sites/host/paths";

/** How the host's account at Stripe stands, in the words they read. */
const ACCOUNT: Record<string, { says: string; button: string }> = {
  started: { says: "You've started, and Stripe still needs a few details.", button: "Carry on at Stripe" },
  in_review: {
    says: "Stripe is checking your details. It usually takes a few minutes.",
    button: "See it at Stripe",
  },
  needs_more: {
    says: "Stripe needs something more from you before it can pay you.",
    button: "Give it to Stripe",
  },
  ready: {
    says: "Payouts go to your Stripe account, and from there to your bank.",
    button: "Change it at Stripe",
  },
};

/**
 * Where payouts go outside India (ADR 0066): the host's name, a business's tax number if it has one, then Stripe's own pages,
 * which check who they are and take their bank details. Coming back asks the server, which asks Stripe. Starting needs a
 * sign-in in the last 10 minutes, as changing a UPI ID does.
 */
export function ConnectTile({ details }: { details: PayoutDetails }) {
  const [, navigate] = useLocation();
  const back = new URLSearchParams(useSearch()).has("payouts");
  const start = useStartOnboarding();
  const { mutate: check } = useCheckOnboarding();
  const asked = useRef(false);
  const [name, setName] = useState(details.payee?.name ?? "");
  const [number, setNumber] = useState("");
  const [shown, setShown] = useState(false);
  const kind = details.taxNumbers[0];
  const stands = details.account ? ACCOUNT[details.account] : undefined;
  const needsSignIn =
    start.error instanceof ApiError && start.error.type === "/problems/fresh-sign-in-required";
  useEffect(() => {
    if (back && !asked.current) {
      asked.current = true;
      check();
    }
  }, [back, check]);
  return (
    <Tile as="section" aria-labelledby="connect-title" className="flex flex-col gap-4">
      <SectionHeader id="connect-title">Where you&apos;re paid</SectionHeader>
      {stands && (
        <p
          role="status"
          className={details.account === "ready" ? "text-small text-live" : "text-small text-ink"}
        >
          {stands.says}
        </p>
      )}
      {!details.payoutsAvailable && (
        <p className="text-small text-ink">Payouts can&apos;t be set up on this server yet.</p>
      )}
      <form
        noValidate
        className="flex flex-col gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          setShown(true);
          if (name.trim() !== "") {
            start.mutate(
              {
                name: name.trim(),
                ...(kind && number.trim() !== "" ? { taxType: kind.type, taxNumber: number.trim() } : {}),
              },
              { onSuccess: ({ url }) => window.location.assign(url) },
            );
          }
        }}
      >
        <Field
          label="Your full name, or your business's"
          value={name}
          autoComplete="name"
          maxLength={85}
          error={shown && name.trim() === "" ? "Write your name as it is on official papers." : undefined}
          hint="As it is on official papers."
          onChange={(event) => setName(event.target.value)}
        />
        {kind && (
          <Field
            label={`${kind.label}, if you're a registered business`}
            value={number}
            autoComplete="off"
            spellCheck={false}
            maxLength={40}
            hint={
              details.payee?.taxLast4
                ? `The one we have ends in ${details.payee.taxLast4}. Leave it empty to keep it.`
                : `It looks like ${kind.example}. Leave it empty if you don't have one.`
            }
            onChange={(event) => setNumber(event.target.value)}
          />
        )}
        <p className="text-small text-ink-subtle">
          Stripe asks for your papers and your bank account on its own pages. We never see them.
        </p>
        <Button
          type="submit"
          className="self-start"
          busy={start.isPending}
          disabled={!details.payoutsAvailable}
          why="Payouts can't be set up on this server yet."
        >
          {stands?.button ?? "Continue to Stripe"}
        </Button>
      </form>
      {start.error && (
        <div role="alert" className="flex flex-col gap-2">
          <p className="text-small text-danger">{problemMessage(start.error)}</p>
          {needsSignIn && (
            <ConfirmWithPasskey
              onConfirmed={() =>
                start.mutate(start.variables, { onSuccess: ({ url }) => window.location.assign(url) })
              }
            />
          )}
          {needsSignIn && (
            <Button
              variant="ghost"
              className="self-start"
              onClick={() =>
                void signOut().then(() =>
                  navigate(`/sign-in/?next=${encodeURIComponent(HOST_PATHS.payoutDetails)}`),
                )
              }
            >
              Sign in again
            </Button>
          )}
        </div>
      )}
    </Tile>
  );
}

/** A country nobody we work with can pay hosts in (ADR 0066): plain, and not the person's to fix. */
export function NoPayouts() {
  return (
    <Tile as="section" aria-labelledby="no-payouts-title" className="flex flex-col gap-2">
      <SectionHeader id="no-payouts-title">We can&apos;t pay hosts in your country yet</SectionHeader>
      <p className="text-small text-ink-subtle">
        Nobody we work with pays people there, so a laptop there can&apos;t be listed. There&apos;s nothing
        for you to set up until that changes.
      </p>
    </Tile>
  );
}
