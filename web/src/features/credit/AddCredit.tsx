import { useState } from "react";
import type { UseQueryResult } from "@tanstack/react-query";
import { useSaveBillingDetails, type BillingDetails } from "@/api/wallet";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Select } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { cn } from "@/lib/cn";
import { currencySign, formatMoney, formatShort, parseMoney } from "@/lib/money";
import { region } from "@/lib/region";
import { ApiError } from "@/api/errors";
import { askForCredit, useTopUps } from "@/api/top-ups";
import { problemMessage } from "@/lib/problems";
import { CheckoutUnavailable, checkoutAvailable } from "./checkout";
import { usePay, type Payment } from "./usePay";

/** The packs offered first, until the wallet says what they are in the account's currency; any other amount can be typed. */
const PACKS = [10_000, 50_000, 100_000, 200_000];

/**
 * Add credit (ADR 0039), beside the balance in Credit's card: a pack or an amount, then Pay, which opens Razorpay's Checkout, or Stripe's page outside India. What it says under the button
 * is always the server's word: "Adding ₹500…" until the server has the captured payment, then "₹500 added". The line
 * keeps its height whatever it says, so nothing below it moves.
 */
export function AddCredit({
  details,
  packs = PACKS,
  returned = null,
  empty = false,
}: {
  details: UseQueryResult<BillingDetails>;
  /** The wallet's own, in the account's currency, once it has loaded. */
  packs?: number[];
  /** The top-up whose payment the person is back from, on the provider's own page (ADR 0066). */
  returned?: string | null;
  /** Whether they have nothing to spend, so while it can't be added they're told whom to ask. */
  empty?: boolean;
}) {
  const { payment, start, reset } = usePay(returned);
  const [picked, setPack] = useState<number | null | undefined>(undefined);
  const pack = picked === undefined ? (packs[1] ?? packs[0] ?? null) : picked;
  // GST's invoice needs a state in India; elsewhere tax is worked out from the country.
  const inIndia = region().country === "IN";
  const [typed, setTyped] = useState("");
  const typedPaise = typed === "" ? null : parseMoney(typed);
  const amountPaise =
    pack ??
    (typedPaise !== null && typedPaise > 0 && (!inIndia || typedPaise % 100 === 0) ? typedPaise : null);
  const amountError =
    pack === null && typed !== "" && amountPaise === null
      ? inIndia
        ? "Whole rupees, more than nothing."
        : "Enter an amount, like 10."
      : undefined;
  // GST needs the buyer's state on every invoice (CBIC circular 242/2024), so a renter without one picks it here, once, beside
  // Pay; it's saved as they pay and never asked again. GSTIN and a business name stay in Account's Billing.
  const savedState = details.data?.details?.stateCode ?? null;
  const [pickedState, setPickedState] = useState("");
  const saveDetails = useSaveBillingDetails();
  const askState = inIndia && details.data !== undefined && savedState === null;
  const stateSet = !inIndia || savedState !== null || pickedState !== "";
  const busy =
    saveDetails.isPending ||
    payment.step === "ordering" ||
    payment.step === "paying" ||
    payment.step === "confirming";
  // Outside India the provider has its own page, so there's no script for this build to name.
  const available = !inIndia || checkoutAvailable();

  const topUps = useTopUps();

  const choose = (paise: number | null) => {
    setPack(paise);
    if (!busy) {
      reset();
    }
  };

  if (topUps === "held") {
    return (
      <section aria-labelledby="add-credit" className="flex flex-col justify-center gap-2 md:h-full">
        <h2 id="add-credit" className="text-section">
          Free credit during the pilot
        </h2>
        <p className="text-body text-ink-subtle">
          {empty
            ? askForCredit()
            : "IdleO is in an invite-only pilot, and everyone runs on free credit. Adding money opens later."}
        </p>
      </section>
    );
  }

  const form = (
    <section aria-labelledby="add-credit" className="flex flex-col gap-4">
      <h2 id="add-credit" className="text-section">
        Add credit
      </h2>
      <div role="group" aria-label="Amount" className="segments tabular">
        {packs.map((paise) => (
          <button
            key={paise}
            type="button"
            aria-pressed={pack === paise}
            data-testid={`pack-${paise}`}
            disabled={busy}
            className="segment"
            onClick={() => choose(paise)}
          >
            {formatShort(paise)}
          </button>
        ))}
        <button
          type="button"
          aria-pressed={pack === null}
          disabled={busy}
          className="segment"
          onClick={() => choose(null)}
        >
          Another amount
        </button>
      </div>
      {pack === null && (
        <Field
          label={`Amount, in ${currencySign()}`}
          type="number"
          inputMode="numeric"
          step="1"
          min="1"
          value={typed}
          disabled={busy}
          error={amountError}
          hint={inIndia ? "Whole rupees." : undefined}
          onChange={(event) => {
            setTyped(event.target.value);
            reset();
          }}
        />
      )}
      {inIndia ? (
        <InvoiceLine details={details} />
      ) : (
        <p className="min-h-4.5 text-caption text-ink-subtle">
          Any tax due where you live is added as you pay. Your receipt goes to the address you give there.
        </p>
      )}
      {/* Drawn once the billing details say whether a state is asked for: a button drawn first would be pushed down by
          the question. Until then its own shape holds its place, beside what paying is. */}
      {details.isPending ? (
        <div className="flex flex-col gap-2 md:flex-row-reverse md:items-start md:justify-between md:gap-6">
          <div
            aria-hidden="true"
            className="skeleton min-h-control w-full shrink-0 rounded-control md:w-28 pointer-coarse:min-h-touch"
          />
          <PaymentLine payment={payment} available={available} inIndia={inIndia} />
        </div>
      ) : (
        <>
          {askState && (
            <Select
              label="Your state"
              data-testid="state"
              value={pickedState}
              disabled={busy}
              error={saveDetails.isError ? problemMessage(saveDetails.error) : undefined}
              hint="Asked once, for your receipts."
              onChange={(event) => setPickedState(event.target.value)}
            >
              <option value="" disabled>
                Choose a state
              </option>
              {details.data.states.map((state) => (
                <option key={state.code} value={state.code}>
                  {state.name}
                </option>
              ))}
            </Select>
          )}
          <div className="flex flex-col gap-2 md:flex-row-reverse md:items-start md:justify-between md:gap-6">
            <Button
              className="w-full shrink-0 md:w-auto"
              data-testid="pay"
              busy={busy}
              disabled={!available || !stateSet || amountPaise === null}
              why={
                !available
                  ? "Payments aren't set up on this server"
                  : amountPaise === null
                    ? "Choose an amount first"
                    : stateSet
                      ? undefined
                      : details.data
                        ? "Choose your state first"
                        : "We need your billing details first, and they haven't loaded"
              }
              onClick={() => {
                if (amountPaise === null) {
                  return;
                }
                if (askState) {
                  saveDetails.mutate(
                    { stateCode: pickedState, gstin: null, businessName: null },
                    { onSuccess: () => void start(amountPaise) },
                  );
                } else {
                  void start(amountPaise);
                }
              }}
            >
              {amountPaise === null ? "Pay" : `Pay ${formatMoney(amountPaise)}`}
            </Button>
            <PaymentLine payment={payment} available={available} inIndia={inIndia} />
          </div>
        </>
      )}
    </section>
  );
  // Its own shape, with nothing in it to press, until it's known whether credit can be added at all.
  return topUps === "open" ? (
    form
  ) : (
    <div className="relative" role="status" aria-label="Loading how to add credit">
      <div aria-hidden="true" className="invisible">
        {form}
      </div>
      <div aria-hidden="true" className="skeleton absolute inset-0 rounded-control" />
    </div>
  );
}

/** Who the receipt or invoice will be for: one line, whatever it says. */
function InvoiceLine({ details }: { details: UseQueryResult<BillingDetails> }) {
  if (!details.data) {
    return details.isError ? (
      <p className="min-h-4.5 text-caption text-ink-subtle">We couldn&apos;t load your billing details.</p>
    ) : (
      <div className="flex min-h-4.5 items-center">
        <SkeletonLine size="caption" width="w-2/3" />
      </div>
    );
  }
  const saved = details.data.details;
  const state = details.data.states.find((choice) => choice.code === saved?.stateCode);
  return (
    <p className="min-h-4.5 text-caption text-ink-subtle">
      {saved && state ? (
        <>
          Your {details.data.gstPercent > 0 ? "invoice" : "receipt"} goes to {saved.businessName ?? "you"} in{" "}
          {state.name}
          {saved.gstin ? `, GSTIN ${saved.gstin}` : ""}.
        </>
      ) : (
        <>Your receipt goes to you; a business adds its GSTIN in Account, Billing.</>
      )}
    </p>
  );
}

/** Where the payment stands, in the server's words; two lines tall always. */
function PaymentLine({
  payment,
  available,
  inIndia,
}: {
  payment: Payment;
  available: boolean;
  inIndia: boolean;
}) {
  const text = (() => {
    switch (payment.step) {
      case "idle":
        if (!inIndia) {
          return "Paid on Stripe's own page. We never see your card details.";
        }
        return available
          ? "Paid through Razorpay by UPI, card or net banking. We never see your card or UPI details."
          : "Payments aren't set up on this server.";
      case "ordering":
        return "Starting the payment…";
      case "paying":
        return inIndia ? "Finish paying in Razorpay's window." : "Opening Stripe's page…";
      case "confirming":
        return payment.slow
          ? `Adding ${formatMoney(payment.amountPaise)}… ${inIndia ? "Razorpay" : "Stripe"} is taking longer than usual to confirm it. We'll keep checking; you can leave this page.`
          : `Adding ${formatMoney(payment.amountPaise)}…`;
      case "added":
        return `${formatMoney(payment.amountPaise)} added.`;
      case "failed":
        return `${payment.reason} No credit was added.`;
      case "problem":
        return problemWords(payment.error);
    }
  })();
  const problem = payment.step === "failed" || payment.step === "problem";
  return (
    <p
      role={problem ? "alert" : "status"}
      data-testid="payment"
      data-step={payment.step}
      data-slow={payment.step === "confirming" && payment.slow ? "true" : undefined}
      className={cn(
        "min-h-9 text-small",
        problem ? "text-danger" : payment.step === "added" ? "font-semibold text-ink" : "text-ink-subtle",
      )}
    >
      {text}
    </p>
  );
}

/** Why a payment couldn't start: the server's own detail for the limits, which says what the renter can add. */
function problemWords(error: unknown): string {
  if (error instanceof CheckoutUnavailable) {
    return "Razorpay couldn't load. Check your connection and reload.";
  }
  if (
    error instanceof ApiError &&
    (error.type === "/problems/top-up-out-of-limits" ||
      error.type === "/problems/too-many-failed-payments") &&
    error.detail
  ) {
    return error.detail;
  }
  return problemMessage(error);
}
