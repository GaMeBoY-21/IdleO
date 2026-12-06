import { Landmark } from "lucide-react";
import { usePayoutSummary } from "@/api/payouts";
import { AppLink } from "@/components/ui/AppLink";
import { formatPaise } from "@/lib/money";
import { formatDayMonth } from "@/lib/time";
import { HOST_PATHS } from "@/sites/host/paths";

/**
 * The host's next payout in the top bar (web/DESIGN.md "Navigation"): when, and how much is payable now, a link to
 * Payouts. Its width is held for the day and up to ₹9,999.99 before the summary arrives, so the bar never moves.
 */
export function NextPayoutChip() {
  const summary = usePayoutSummary().data;
  const text = summary
    ? `${formatDayMonth(summary.nextPayoutAt)}${summary.payablePaise > 0 ? ` · ${formatPaise(summary.payablePaise)}` : ""}`
    : "";
  return (
    <AppLink
      href={HOST_PATHS.payouts}
      className="flex min-h-control items-center gap-2 rounded-full border border-hairline bg-surface-1 px-4 text-small text-ink-muted transition-colors duration-press hover:bg-surface-2 hover:text-ink"
    >
      <Landmark aria-hidden="true" className="size-4 text-ink-subtle" strokeWidth={1.75} />
      <span className="text-ink-subtle">Next payout</span>
      <span className="min-w-payout tabular text-ink">{text}</span>
    </AppLink>
  );
}
