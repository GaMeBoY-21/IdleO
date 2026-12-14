import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { useLocation, useSearch } from "wouter";
import { useAcceptNotices } from "@/api/account";
import { useMarkets, useSaveRegion } from "@/api/markets";
import { useMe } from "@/api/queries";
import { signOut, useAuth } from "@/auth";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { Button } from "@/components/ui/Button";
import { Select } from "@/components/ui/Inputs";
import { Skeleton } from "@/components/ui/Skeleton";
import { config } from "@/config";
import { destinationAfterSignIn } from "@/features/after-sign-in";
import { NotOpenYet } from "@/features/region/NotOpenYet";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { browserTimeZone, countryName, likelyCountry } from "@/lib/countries";
import { problemMessage } from "@/lib/problems";
import { siteLink } from "@/lib/site-links";
import { useTitle } from "@/lib/title";

/**
 * The Terms and the privacy notice (ADR 0037), before anything else: on a first sign-in, with "I'm 18 or older", and
 * again, once, whenever either changes. Agreeing is recorded by the server; the person then carries on where they
 * were going.
 */
export function Agree() {
  useTitle("Before you start");
  // Blank until sign-in is restored: a card with only its title would grow when the rest arrives.
  return (
    <RequireAuth fallback={<div className="min-h-dvh" />}>
      <AgreeStep />
    </RequireAuth>
  );
}

function AgreeStep() {
  const auth = useAuth();
  const client = useQueryClient();
  const [, navigate] = useLocation();
  const next = new URLSearchParams(useSearch()).get("next");
  const me = useMe();
  const accept = useAcceptNotices();
  const [agreed, setAgreed] = useState(false);
  const [adult, setAdult] = useState(false);
  const [missing, setMissing] = useState(false);
  const markets = useMarkets();
  const saveRegion = useSaveRegion();
  const [chosen, setChosen] = useState<string | null>(null);
  const email = auth.status === "signed-in" ? auth.user.email : null;
  const notices = me.data?.notices;
  const askAge = notices ? !notices.ageConfirmed : true;
  // Where they are is asked once, with their first agreement (ADR 0066): it decides their currency and what's open to them.
  const askCountry = me.data ? !me.data.region.said : true;
  const side = config.site === "host" ? "hosting" : "renting";
  const country = chosen ?? likelyCountry();
  const market = markets.data?.countries.find((each) => each.country === country);
  const closed = askCountry && market !== undefined && !market[side];
  const changed = notices ? notices.ageConfirmed && !notices.accepted : false;

  const leave = () => void destinationAfterSignIn(client, next).then((to) => navigate(to, { replace: true }));

  // Already agreed (a bookmark, or the back button): nothing to do here.
  useEffect(() => {
    if (notices?.accepted) {
      leave();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [notices?.accepted]);

  const submit = () => {
    if (!notices) {
      return;
    }
    if (!agreed || (askAge && !adult)) {
      setMissing(true);
      return;
    }
    setMissing(false);
    accept.mutate(
      {
        termsVersion: notices.termsVersion,
        privacyVersion: notices.privacyVersion,
        ageConfirmed: adult,
        ...(askCountry ? { country } : {}),
      },
      {
        onSuccess: () => {
          // Their times are shown in the zone they're in; it isn't worth keeping them here if it can't be saved.
          if (askCountry) {
            saveRegion.mutate({ timeZone: browserTimeZone() });
          }
          leave();
        },
      },
    );
  };

  const error = missing
    ? askAge
      ? `Tick both boxes to carry on: the Terms and that you're ${notices?.minimumAge ?? 18} or older.`
      : "Tick the box to carry on."
    : accept.isError
      ? problemMessage(accept.error)
      : undefined;

  return (
    <SignInFrame title="Before you start">
      <p className="mb-8 text-body text-ink-subtle">
        {changed
          ? "Our Terms or Privacy notice changed since you last agreed. Read them, then agree to carry on."
          : "Read our Terms and Privacy notice. You need to agree to them to use IdleO."}
      </p>
      {closed ? (
        <div className="flex flex-col gap-6">
          <NotOpenYet key={country} country={country} side={side} email={email} />
          <Button variant="ghost" onClick={() => setChosen("IN")}>
            I live somewhere else
          </Button>
        </div>
      ) : me.isPending ? (
        <div className="flex flex-col gap-4" role="status" aria-label="Loading">
          <Skeleton className="h-16 w-full" />
          <Skeleton className="h-touch w-full" />
          <Skeleton className="h-touch w-full" />
          <div className="h-4.5" />
          <Skeleton className="h-10 pointer-coarse:h-touch w-full" />
        </div>
      ) : (
        <form
          noValidate
          className="flex flex-col gap-4"
          onSubmit={(event) => {
            event.preventDefault();
            submit();
          }}
        >
          {askCountry && (
            <Select
              label="Where you live"
              value={country}
              onChange={(event) => setChosen(event.target.value)}
            >
              {countries(markets.data?.countries.map((each) => each.country) ?? [country])}
            </Select>
          )}
          <Tick checked={agreed} onChange={setAgreed} testId="agree-terms">
            I agree to the{" "}
            <a className="underline" href={siteLink("/terms/")} target="_blank" rel="noreferrer">
              Terms
            </a>{" "}
            and the{" "}
            <a className="underline" href={siteLink("/privacy/")} target="_blank" rel="noreferrer">
              Privacy notice
            </a>
          </Tick>
          {askAge ? (
            <Tick checked={adult} onChange={setAdult} testId="agree-age">
              I&apos;m {notices?.minimumAge ?? 18} or older
            </Tick>
          ) : (
            <div className="h-touch" aria-hidden="true" />
          )}
          <p role="alert" className="min-h-4.5 text-caption text-danger">
            {error}
          </p>
          <Button type="submit" large block data-testid="agree" busy={accept.isPending}>
            Agree and continue
          </Button>
        </form>
      )}
      <p className="mt-6 text-caption text-ink-subtle">
        {email ? `Signed in as ${email}. ` : ""}
        <button type="button" className="underline" onClick={() => void signOut()}>
          Sign out
        </button>
      </p>
    </SignInFrame>
  );
}

/** The countries as options, by name in the reader's language. */
const countries = (codes: string[]) =>
  codes
    .map((code) => [code, countryName(code)] as const)
    .sort(([, a], [, b]) => a.localeCompare(b))
    .map(([code, name]) => (
      <option key={code} value={code}>
        {name}
      </option>
    ));

function Tick({
  checked,
  onChange,
  children,
  testId,
}: {
  checked: boolean;
  onChange: (checked: boolean) => void;
  children: React.ReactNode;
  testId: string;
}) {
  return (
    <label className="flex min-h-touch cursor-pointer items-center gap-2 text-body">
      <input
        type="checkbox"
        data-testid={testId}
        className="size-5 shrink-0 cursor-pointer accent-volt"
        checked={checked}
        onChange={(event) => onChange(event.target.checked)}
      />
      <span>{children}</span>
    </label>
  );
}
