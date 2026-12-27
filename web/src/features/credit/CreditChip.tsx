import { Wallet } from "lucide-react";
import { useWallet } from "@/api/queries";
import { AppLink } from "@/components/ui/AppLink";
import { formatMoney } from "@/lib/money";

/**
 * The renter's credit in the top bar (web/DESIGN.md "Navigation"): what they can spend, in tabular figures, a link to
 * Credit. Its width is held for up to ₹9,999.99, so the bar never moves.
 */
export function CreditChip() {
  const wallet = useWallet();
  const amount = wallet.data ? formatMoney(wallet.data.availablePaise) : null;
  return (
    <AppLink
      href="/credit/"
      data-testid="credit-chip"
      aria-label={amount ? `Credit, ${amount}` : "Credit"}
      className="credit-chip"
    >
      <Wallet aria-hidden="true" className="size-4 text-ink-subtle" strokeWidth={1.75} />
      <span className="min-w-amount text-center tabular">{amount}</span>
    </AppLink>
  );
}
