import { formatMoney } from "@/lib/money";
import { cn } from "@/lib/cn";

/**
 * An amount of money: exact, in tabular figures, from whole minor units (web/DESIGN.md principle 2). In the account's currency
 * unless it says which; the console always says, since an admin's isn't the record's.
 */
export function Money({
  paise,
  currency,
  className,
}: {
  paise: number;
  currency?: string;
  className?: string;
}) {
  return <span className={cn("tabular", className)}>{formatMoney(paise, currency)}</span>;
}
