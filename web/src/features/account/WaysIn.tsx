import { useState } from "react";
import type { Me } from "@/api/account";
import { ApiError } from "@/api/errors";
import {
  askForEmailCode,
  askForPhoneCode,
  askPermit,
  moveAccount,
  proveWithPasskey,
  useAddPasskey,
  usePasskeys,
  useRefreshMe,
  useRemovePasskey,
  type EmailCodeAsked,
} from "@/api/ways-in";
import { useMarkets } from "@/api/markets";
import { AuthError, type AuthErrorCode, type TakenWayIn, type WayIn } from "@/auth";
import type { TakenError } from "@/auth/types";
import { waysIn } from "@/auth/ways-in";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Hint } from "@/components/ui/Hint";
import { Sheet } from "@/components/ui/Sheet";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { Tag } from "@/components/ui/StatusChip";
import { ErrorState } from "@/components/ui/States";
import { CodeForm } from "@/features/sign-in/CodeForm";
import { codeMessage } from "@/features/sign-in/code-messages";
import { PhoneForm } from "@/features/sign-in/PhoneForm";
import { signInMessage } from "@/features/sign-in/messages";
import { likelyCountry } from "@/lib/countries";
import { problemMessage } from "@/lib/problems";
import { formatDay } from "@/lib/time";
import { toast } from "@/lib/toast";
import { passkeysAvailable } from "@/lib/webauthn";
import { UNDELIVERABLE } from "./words";
import { ROW } from "./NameRow";
import { PasswordRow } from "./PasswordRow";
import { SettingsSection } from "./SettingsSection";
import { ChangeThemElsewhere, EDITS } from "./WaysInParts";

const NAMES: Record<WayIn, string> = { google: "Google", email: "Email", phone: "Phone" };
/** Phone only where the build offers it (IDLEO_PHONE_SIGN_IN): one already linked is still shown, to be removed. */
const PHONE_OFFERED = import.meta.env.IDLEO_PHONE_SIGN_IN !== "off";
/** A password only where the build offers it (ADR 0084): one already set is still shown, to be removed. */
const PASSWORDS = import.meta.env.IDLEO_PASSWORD_SIGN_IN !== "off";
const WAYS: readonly WayIn[] = ["google", "email", "phone"];
const GMAIL = /@(gmail|googlemail)\.com$/i;
/** How this session signed in (the token's own word, `signInMethods`), as a way in. */
const NOW: Record<string, WayIn> = { google: "google", "email-link": "email", phone: "phone" };

type Panel =
  | { kind: "add-phone" | "change-phone" | "add-email" | "change-email" }
  | { kind: "email-sent"; to: string }
  | { kind: "email-code"; to: string; asked: EmailCodeAsked }
  | { kind: "taken"; taken: TakenWayIn };

/** What adding, changing or removing a way in says when the provider refuses it (the sign-in screen's words cover the rest). */
const LINKING: Partial<Record<AuthErrorCode, string>> = {
  "wrong-code": "That code isn't right. Check the text we sent and try again.",
  "code-expired": "That code has expired. Send a new one.",
  "too-many-tries": "That's too many tries for now. Wait an hour and try again.",
  "invalid-phone": "That doesn't look like a phone number. Check it and try again.",
  "region-not-open": "We can't send codes to numbers in that country yet.",
  "codes-paused": "We can't send phone codes just now. Try again later.",
  "robot-check": "We couldn't check this browser. Reload the page and try again.",
  "already-linked": "That's already one of your ways to sign in.",
  taken: "That's another IdleO account's way to sign in.",
  "sign-in-again": "For your safety, sign out and sign in again, then try this.",
  "unavailable-locally": "The local sign-in server can't add ways to sign in. Staging and production can.",
};

/** The proof a `taken` refusal carries, if the provider gave one back. */
const takenIn = (failure: unknown): TakenWayIn | null =>
  failure instanceof AuthError && failure.code === "taken" && "taken" in failure
    ? (failure as TakenError).taken
    : null;

/** An auth or API failure, in the words the person reads. */
function say(error: unknown): string {
  if (error instanceof AuthError) {
    return LINKING[error.code] ?? signInMessage(error) ?? "";
  }
  return problemMessage(error);
}

/**
 * Every way into the account, with Add and Remove (ADR 0068): Google, a code to the email, a phone, and the password (ADR 0084). The last way can't go,
 * and the email can be changed, not removed (receipts go there). Removing or changing one needs a fresh sign-in (a
 * passkey does), signs out every other device, and the person is told. A way in that's another account's moves here
 * only if that account is empty and the person proves it's theirs; otherwise support decides.
 */
export function WaysIn({ me }: { me: Me }) {
  const ways = me.signIn.waysIn;
  const refreshMe = useRefreshMe();
  const passkeys = usePasskeys();
  const [panel, setPanel] = useState<Panel | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  // A permit refused for want of a fresh sign-in: what to try again once a passkey proves it's them.
  const [retry, setRetry] = useState<(() => Promise<void>) | null>(null);
  const held = me.signIn.numberCheck === "support";

  const run = async (key: string, action: () => Promise<void>) => {
    setError(null);
    setRetry(null);
    setBusy(key);
    try {
      await action();
    } catch (failure) {
      const taken = takenIn(failure);
      if (taken) {
        setPanel({ kind: "taken", taken });
      } else if (failure instanceof ApiError && failure.type === "/problems/fresh-sign-in-required") {
        setRetry(() => action);
        setError(problemMessage(failure));
      } else {
        setError(say(failure));
      }
    } finally {
      setBusy(null);
    }
  };

  /** Asks leave first; a removal or change then happens at the provider, and the next token tells the server. */
  const remove = (way: WayIn) =>
    run(`remove-${way}`, async () => {
      await askPermit(way, "remove");
      await waysIn.remove(way);
      await refreshMe();
      toast({ message: `${NAMES[way]} removed. Every other device was signed out.` });
    });

  const change = (way: "email" | "phone") =>
    run(`change-${way}`, async () => {
      await askPermit(way, "change");
      setPanel({ kind: way === "email" ? "change-email" : "change-phone" });
    });

  const proveAndRetry = () =>
    run("passkey", async () => {
      const again = retry;
      await proveWithPasskey();
      if (again) {
        await again();
      }
    });

  const canProve = retry !== null && passkeysAvailable() && (passkeys.data?.passkeys.length ?? 0) > 0;
  const now = new Set(me.signInMethods.flatMap((method) => (NOW[method] ? [NOW[method]] : [])));
  const notices = held || me.signIn.numberCheck === "refused" || error !== null;

  return (
    <>
      <SettingsSection id="ways-title" title="Ways to sign in">
        {notices && (
          <div className="flex flex-col gap-2 py-4">
            {held && (
              <Banner tone="warning">
                This account signed in with a phone number that hadn&apos;t been used for a long time. Until
                we&apos;ve checked it&apos;s yours, adding credit, payouts and changing how you sign in are
                paused. Write to us from Help.
              </Banner>
            )}
            {me.signIn.numberCheck === "refused" && (
              <Banner tone="warning">
                Support found the phone number on this account isn&apos;t yours any more, so it can&apos;t
                sign in here. Remove it, or change it to your number.
              </Banner>
            )}
            {error && (
              <>
                <Banner tone="danger">{error}</Banner>
                {canProve && (
                  <Button
                    variant="secondary"
                    className="self-start"
                    busy={busy === "passkey"}
                    onClick={() => void proveAndRetry()}
                  >
                    Confirm with a passkey
                  </Button>
                )}
              </>
            )}
          </div>
        )}
        {WAYS.filter((way) => PHONE_OFFERED || way !== "phone" || ways.includes(way)).map((way) => {
          const has = ways.includes(way);
          // The account's email is said here, and only here: on its own row, or on Google's when that's how it came.
          const detail =
            way === "email"
              ? me.email
              : way === "phone"
                ? (me.signIn.phoneNumber ?? null)
                : ways.includes("email")
                  ? null
                  : (me.email ?? null);
          return (
            <div
              key={way}
              className={ROW}
              data-way={way}
              data-has={has || undefined}
              data-now={now.has(way) || undefined}
            >
              <div className="setting-text">
                <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-button text-ink">
                  {NAMES[way]}
                  {now.has(way) && <Tag>Signed in now</Tag>}
                </p>
                <p className="text-small break-all text-ink-muted">
                  {has ? (detail ?? "Linked") : "Not added"}
                </p>
                {has && detail === me.email && me.emailUndeliverable && (
                  <p className="text-small text-danger">{UNDELIVERABLE}</p>
                )}
              </div>
              {!EDITS ? null : has ? (
                <div className="flex shrink-0 gap-2">
                  {way !== "google" && (
                    <Button
                      variant="secondary"
                      disabled={held}
                      busy={busy === `change-${way}`}
                      onClick={() => void change(way)}
                    >
                      Change
                    </Button>
                  )}
                  {way !== "email" && (
                    <Button
                      variant="secondary"
                      disabled={held || ways.length < 2}
                      why={ways.length < 2 ? "It's your only way to sign in: add another first." : undefined}
                      busy={busy === `remove-${way}`}
                      onClick={() => void remove(way)}
                    >
                      Remove
                    </Button>
                  )}
                </div>
              ) : (
                <Button
                  variant="secondary"
                  className="shrink-0"
                  disabled={held}
                  busy={busy === `add-${way}`}
                  onClick={() =>
                    way === "google"
                      ? void run("add-google", async () => {
                          await waysIn.addGoogle();
                          await refreshMe();
                          toast({ message: "Google added." });
                        })
                      : setPanel({ kind: way === "email" ? "add-email" : "add-phone" })
                  }
                >
                  Add
                </Button>
              )}
            </div>
          );
        })}
        {me.email && (PASSWORDS || me.signIn.password) && (
          <PasswordRow me={me} email={me.email} held={held} />
        )}
        {!EDITS && <ChangeThemElsewhere />}
        {EDITS && panel && (
          <div className="flex flex-col gap-4 py-4">
            <PanelBody
              panel={panel}
              onClose={() => setPanel(null)}
              onDone={async (message) => {
                setPanel(null);
                await refreshMe();
                toast({ message });
              }}
              onNext={setPanel}
              onTaken={(taken) => setPanel({ kind: "taken", taken })}
            />
          </div>
        )}
      </SettingsSection>
      <Passkeys passkeys={passkeys} />
    </>
  );
}

function PanelBody({
  panel,
  onClose,
  onDone,
  onNext,
  onTaken,
}: {
  panel: Panel;
  onClose: () => void;
  onDone: (message: string) => Promise<void>;
  /** The email's next step: its code, or the link that was sent. */
  onNext: (panel: Panel) => void;
  onTaken: (taken: TakenWayIn) => void;
}) {
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [email, setEmail] = useState("");
  const markets = useMarkets(panel.kind === "add-phone" || panel.kind === "change-phone");

  const cancel = (
    <Button variant="ghost" onClick={onClose} disabled={busy}>
      Cancel
    </Button>
  );

  if (panel.kind === "email-sent") {
    return (
      <>
        <p className="text-body">
          We sent a link to <strong className="font-semibold break-all">{panel.to}</strong>. Open it to make
          it your address: until then, nothing changes.
        </p>
        <Button variant="ghost" onClick={onClose}>
          Done
        </Button>
      </>
    );
  }

  if (panel.kind === "email-code") {
    return (
      <CodeForm
        email={panel.to}
        asked={panel.asked}
        submit="Add this email"
        onConfirmed={async (linkCode) => {
          await waysIn.addEmail(panel.to, linkCode);
          await onDone("Email added. You can sign in with it now.");
        }}
      >
        {cancel}
      </CodeForm>
    );
  }

  if (panel.kind === "taken") {
    const what = panel.taken.way === "phone" ? "number" : "Google account";
    const move = async () => {
      setError(null);
      setBusy(true);
      try {
        await moveAccount(await panel.taken.proveOtherAccount());
        await panel.taken.linkAfterMove();
        await onDone(`The ${what} is yours here now. The other account was closed.`);
      } catch (failure) {
        setError(say(failure));
      } finally {
        setBusy(false);
      }
    };
    return (
      <>
        <p className="text-body">
          That {what} already signs in to another IdleO account. If that account is yours and was never used,
          we can close it and bring the {what} here. If it was used, write to us from Help: we never join two
          accounts&apos; money.
        </p>
        {error && <Banner tone="danger">{error}</Banner>}
        <div className="flex flex-wrap gap-2">
          <Button busy={busy} onClick={() => void move()}>
            Close it and bring the {what} here
          </Button>
          {cancel}
        </div>
      </>
    );
  }

  if (panel.kind === "add-email" || panel.kind === "change-email") {
    const changing = panel.kind === "change-email";
    const submit = async () => {
      const address = email.trim();
      if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(address)) {
        setError("That doesn't look like an email address.");
        return;
      }
      setError(null);
      setBusy(true);
      try {
        if (changing) {
          await waysIn.changeEmail(address);
          onNext({ kind: "email-sent", to: address });
        } else if (GMAIL.test(address)) {
          // A Gmail address is proven by signing in to it with Google (ADR 0068).
          await waysIn.addGoogle(address);
          await onDone("Google added, with its email.");
        } else {
          onNext({ kind: "email-code", to: address, asked: await askForEmailCode(address) });
        }
      } catch (failure) {
        const taken = takenIn(failure);
        if (taken) {
          onTaken(taken);
        } else {
          setError(changing || failure instanceof AuthError ? say(failure) : codeMessage(failure));
        }
      } finally {
        setBusy(false);
      }
    };
    return (
      <form
        noValidate
        className="flex flex-col gap-2"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <Field
          label={changing ? "New email" : "Email"}
          type="email"
          autoComplete="email"
          inputMode="email"
          value={email}
          error={error ?? undefined}
          hint={changing ? "We send a link to it; your address changes once it's opened." : undefined}
          onChange={(event) => setEmail(event.target.value)}
        />
        <div className="flex flex-wrap gap-2">
          <Button type="submit" busy={busy}>
            {changing
              ? "Send the link"
              : GMAIL.test(email.trim())
                ? "Continue with Google"
                : "Email me a code"}
          </Button>
          {cancel}
        </div>
      </form>
    );
  }

  // A phone to add, or a new one in place of the old.
  const changing = panel.kind === "change-phone";
  if (markets.isPending) {
    return (
      <div className="flex flex-col gap-2" role="status" aria-label="Loading the phone form">
        <SkeletonLine size="small" width="w-1/4" />
        <SkeletonLine size="card" width="w-full" />
      </div>
    );
  }
  if (markets.isError) {
    return (
      <ErrorState
        error={markets.error}
        what="the countries"
        onRetry={() => void markets.refetch()}
        retrying={markets.isFetching}
      />
    );
  }
  const countries = markets.data.countries.flatMap((market) =>
    (market.renting || market.hosting) && market.callingCode
      ? [{ country: market.country, callingCode: market.callingCode }]
      : [],
  );
  return (
    <>
      <PhoneForm
        countries={countries}
        defaultCountry={likelyCountry()}
        submit={changing ? "Text a code to the new number" : "Text me a code"}
        send={async (phoneNumber) => {
          await askForPhoneCode(phoneNumber);
          try {
            return await (changing ? waysIn.changePhone(phoneNumber) : waysIn.addPhone(phoneNumber));
          } catch (failure) {
            const taken = takenIn(failure);
            if (taken) {
              onTaken(taken);
            }
            throw failure;
          }
        }}
        onConfirmed={() =>
          void onDone(changing ? "Number changed. Every other device was signed out." : "Phone added.")
        }
      />
      {cancel}
    </>
  );
}

/**
 * Passkeys: a quick way to prove it's you when something needs a fresh sign-in. Not a way to sign in (ADR 0068). Each
 * device a row; Add a passkey asks for the device's name in a small dialog, then the browser makes it.
 */
function Passkeys({ passkeys }: { passkeys: ReturnType<typeof usePasskeys> }) {
  const add = useAddPasskey();
  const removing = useRemovePasskey();
  const [adding, setAdding] = useState(false);
  const [name, setName] = useState("");
  const available = passkeysAvailable();

  // At the end of the row that says there are none, or of a row of its own under the ones there are.
  const addOne = available && (
    <Button
      variant="secondary"
      onClick={() => {
        add.reset();
        setAdding(true);
      }}
    >
      Add a passkey
    </Button>
  );

  return (
    <SettingsSection
      id="passkeys-title"
      title={
        <span className="flex items-center gap-1">
          Passkeys
          <Hint about="passkeys">
            When something asks you to sign in again, a passkey on this device does instead. It doesn&apos;t
            sign you in.
          </Hint>
        </span>
      }
    >
      {passkeys.isPending ? (
        // As tall as "No passkeys yet.", what most accounts see.
        <div className={ROW} role="status" aria-label="Loading your passkeys">
          <SkeletonLine size="small" width="w-1/2" />
        </div>
      ) : passkeys.isError ? (
        <div className="py-4">
          <ErrorState
            error={passkeys.error}
            what="your passkeys"
            onRetry={() => void passkeys.refetch()}
            retrying={passkeys.isFetching}
          />
        </div>
      ) : passkeys.data.passkeys.length === 0 ? (
        <div className={ROW}>
          <p className="text-small text-ink-subtle" data-testid="no-passkeys">
            {available ? "No passkeys yet." : "No passkeys yet. This browser can't make them."}
          </p>
          {addOne}
        </div>
      ) : (
        passkeys.data.passkeys.map((passkey) => (
          <div key={passkey.id} className={ROW}>
            <div className="setting-text">
              <p className="text-button break-all text-ink">{passkey.name}</p>
              <p className="text-small text-ink-muted">Added {formatDay(passkey.createdAt)}</p>
            </div>
            <Button
              variant="secondary"
              className="shrink-0"
              busy={removing.isPending && removing.variables === passkey.id}
              onClick={() => removing.mutate(passkey.id)}
            >
              Remove
            </Button>
          </div>
        ))
      )}
      {passkeys.data && passkeys.data.passkeys.length > 0 && addOne && (
        <div className={ROW}>
          <p className="text-small text-ink-subtle">On another device too?</p>
          {addOne}
        </div>
      )}
      {removing.isError && (
        <div className="py-4">
          <Banner tone="danger">{problemMessage(removing.error)}</Banner>
        </div>
      )}
      <Sheet open={adding} onOpenChange={setAdding} title="Add a passkey">
        <form
          noValidate
          className="flex flex-col gap-4"
          onSubmit={(event) => {
            event.preventDefault();
            const chosen = name.trim() || "This device";
            add.mutate(chosen, {
              onSuccess: () => {
                setName("");
                setAdding(false);
              },
            });
          }}
        >
          <Field
            label="Device name"
            placeholder="This device"
            maxLength={60}
            value={name}
            onChange={(event) => setName(event.target.value)}
          />
          {add.isError && (
            <Banner tone="danger">
              {add.error instanceof DOMException
                ? "No passkey was made. Try again, and choose this device when your browser asks."
                : problemMessage(add.error)}
            </Banner>
          )}
          <div className="flex flex-wrap justify-end gap-2">
            <Button variant="secondary" onClick={() => setAdding(false)} disabled={add.isPending}>
              Cancel
            </Button>
            <Button type="submit" busy={add.isPending}>
              Add a passkey
            </Button>
          </div>
        </form>
      </Sheet>
    </SettingsSection>
  );
}
