import { Link, useSearch } from "wouter";
import { useBillingDetails } from "@/api/wallet";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { BillingDetailsTile } from "@/features/credit/BillingDetailsTile";
import { region } from "@/lib/region";
import { useTitle } from "@/lib/title";

/**
 * Billing (web/DESIGN.md "Account"): who the invoices and receipts are for (ADR 0039). In India the state, which decides
 * how GST is split, and a business's GSTIN and name; elsewhere the provider asks for the address and tax number as the
 * person pays (ADR 0066). Credit's "Invoice details" opens it, and leads back once they're saved.
 */
export function Billing() {
  useTitle("Billing");
  const india = region().country === "IN";
  const details = useBillingDetails(india);
  const fromCredit = new URLSearchParams(useSearch()).get("next") === "/credit/";
  return (
    <AccountFrame title="Billing" trail={[{ href: "/account/", label: "Account" }]}>
      {india ? (
        <BillingDetailsTile details={details} />
      ) : (
        <p className="text-body text-ink-subtle">
          Your address and tax number are asked for as you pay, on the payment provider&apos;s page.
        </p>
      )}
      {fromCredit && (
        <Link href="/credit/" className="self-start text-button text-ink underline underline-offset-4">
          Back to Credit
        </Link>
      )}
    </AccountFrame>
  );
}
