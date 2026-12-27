import { useBillingDetails } from "@/api/wallet";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { BillingDetailsTile } from "@/features/credit/BillingDetailsTile";
import { region } from "@/lib/region";
import { useTitle } from "@/lib/title";

/**
 * Billing (web/DESIGN.md "Settings"): who the invoices and receipts are for (ADR 0039). In India the state, which decides
 * how GST is split, and a business's GSTIN and name; elsewhere the provider asks for the address and tax number as the
 * person pays (ADR 0066). The state alone is also asked beside Pay, the first time.
 */
export function Billing() {
  useTitle("Billing");
  const india = region().country === "IN";
  const details = useBillingDetails(india);
  return (
    <AccountFrame title="Billing" trail={[{ href: "/account/", label: "Account" }]}>
      {india ? (
        <BillingDetailsTile details={details} />
      ) : (
        <p className="text-body text-ink-subtle">
          Your address and tax number are asked for as you pay, on the payment provider&apos;s page.
        </p>
      )}
    </AccountFrame>
  );
}
