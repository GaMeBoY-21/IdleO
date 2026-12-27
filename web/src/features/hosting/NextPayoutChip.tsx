import { Landmark } from "lucide-react";
import { usePayoutSummary } from "@/api/payouts";
import { AppLink } from "@/components/ui/AppLink";
import { formatMoney } from "@/lib/money";
import { nextPayoutDay } from "@/lib/payouts";
import { formatDayMonth } from "@/lib/time";
import { HOST_PATHS } from "@/sites/host/paths";

/**
 * The host's next payout in the top bar (web/DESIGN.md "Navigation"): when, and how much is payable now, a link to
 * Payouts. Its width is held for the day and up to ₹9,999.99 before the summary arrives, so the bar never moves.
 */
export function NextPayoutChip() {
  const summary = usePayoutSummary().data;
  const text = summary
    ? `${nextPayoutDay(summary, formatDayMonth)}${summary.payablePaise > 0 ? ` · ${formatMoney(summary.payablePaise)}` : ""}`
    : "";
  return (
    <AppLink
      href={HOST_PATHS.payouts}
      className="flex min-h-control items-center gap-2 rounded-control border border-hairline bg-surface-1 px-2 text-small text-ink-muted transition-colors duration-press hover:bg-surface-2 hover:text-ink"
    >
      <Landmark aria-hidden="true" className="size-4 text-ink-subtle" strokeWidth={1.75} />
      {/* On a tablet the bar needs the room: read out, not shown. */}
      <span className="text-ink-subtle max-xl:sr-only">Next payout</span>
      <span className="min-w-payout tabular text-ink">{text}</span>
    </AppLink>
  );
}
