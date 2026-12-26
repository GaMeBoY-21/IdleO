import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { currencySign, formatMoney, parseMoney } from "@/lib/money";
import { formatDuration } from "@/lib/time";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminUser } from "./api";
import { useCan } from "./permissions";
import { SmallField } from "./ui";

/** What this admin may still give without another's approval (ADR 0083), read again each time a sheet opens. */
export function useCreditAllowance(open: boolean) {
  const can = useCan();
  return useQuery({
    queryKey: [ADMIN, "credit-allowance"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/credit-grants/allowance")),
    enabled: open && can("money.adjust") && can("money.read"),
    staleTime: 0,
  });
}

/** "@asha", or the masked email of someone who hasn't chosen a name. */
const nameOf = (user: AdminUser) => (user.username ? `@${user.username}` : (user.email ?? "this person"));

/**
 * Free credit for one account (ADR 0083): a small amount is added right away, and one above what an admin may give alone
 * waits for approval. The sheet says which before it's confirmed, and shows the new balance after.
 */
export function GiveCredit({
  user,
  open,
  onOpenChange,
}: {
  user: AdminUser;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const [amount, setAmount] = useState("");
  const [given, setGiven] = useState<{ paise: number; balance: number | null; currency: string } | null>(
    null,
  );
  const allowance = useCreditAllowance(open);
  const paise = parseMoney(amount, user.currency);
  const good = paise !== null && paise > 0;
  return (
    <ActionSheet
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          setAmount("");
          setGiven(null);
        }
        onOpenChange(next);
      }}
      title={`Give credit to ${nameOf(user)}`}
      change={
        <span data-testid="when-added">
          {good
            ? `${formatMoney(paise, user.currency)} of free credit is added to their wallet. `
            : "Free credit, added to their wallet. "}
          {allowance.data && (
            <WhenAdded paise={good ? paise : 0} currency={user.currency} may={allowance.data} />
          )}
        </span>
      }
      confirm="Give credit"
      extra={
        <SmallField
          name="amount"
          label={`Amount in ${currencySign(user.currency)}`}
          value={amount}
          onChange={setAmount}
          inputMode="decimal"
        />
      }
      outcome={
        given && (
          <p className="text-body" data-testid="credit-given">
            {formatMoney(given.paise, given.currency)} added.{" "}
            {given.balance !== null && `Their balance is now ${formatMoney(given.balance, given.currency)}.`}
          </p>
        )
      }
      onConfirm={async (reason) => {
        if (!good) {
          throw new SheetProblem("Give an amount above zero, like 500 or 12.50.");
        }
        const answer = await adminData(
          adminApi.POST("/admin/v1/credit-grants", { body: { userId: user.id, paise, reason } }),
        );
        // Above what an admin gives alone it's a request for approval, which the sheet says by itself.
        if ("amountPaise" in answer) {
          setGiven({
            paise: answer.amountPaise,
            balance: answer.walletBalancePaise ?? null,
            currency: answer.currency,
          });
        }
      }}
    />
  );
}

interface Allowance {
  atOncePaise: number;
  dayPaise: number;
  leftPaise: number;
  currency: string;
  waitSeconds?: number | null;
}

/** Which way a grant goes, before it's confirmed: right away, or how long it waits and why. */
function WhenAdded({ paise, currency, may }: { paise: number; currency: string; may: Allowance }) {
  const most = formatMoney(may.atOncePaise, may.currency);
  const left = formatMoney(may.leftPaise, may.currency);
  if (currency !== may.currency) {
    return (
      <>
        It&apos;s added right away if it&apos;s worth no more than {most}, with {left} left of what you can
        give in 24 hours. Above that it waits for approval.
      </>
    );
  }
  if (paise === 0) {
    return (
      <>
        Up to {most} at a time is added right away, and you have {left} left to give in these 24 hours. More
        than that waits for approval.
      </>
    );
  }
  if (paise <= may.atOncePaise && paise <= may.leftPaise) {
    return <strong className="font-semibold text-ink">Added right away.</strong>;
  }
  return (
    <strong className="font-semibold text-ink">
      {may.waitSeconds == null
        ? "Waits for another admin to approve it, "
        : `Waits ${formatDuration(new Date(0).toISOString(), may.waitSeconds * 1000)}, as nobody else can approve it, `}
      {paise > may.atOncePaise
        ? `because it's more than ${most} at once.`
        : `because you have ${left} left of the ${formatMoney(may.dayPaise, may.currency)} you can give in 24 hours.`}
    </strong>
  );
}
