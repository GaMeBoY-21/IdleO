import { buttonClasses } from "@/components/ui/Button";
import { Link } from "wouter";
import { Page } from "@/components/shell/AppShell";
import { KeyValueList } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import { useAfterPaint } from "@/lib/after-first-screen";
import { useTitle } from "@/lib/title";
import { HOST_PATHS } from "@/sites/host/paths";
import { usePayoutDetails } from "@/api/payouts";
import { maskedPan } from "@/lib/pan";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { PayoutHistory, PayoutsTile, StatementTile } from "./Payouts";
import { region } from "@/lib/region";

/**
 * The host site's Payouts tab (ADR 0040, ADR 0058): what's available and pending, the next payout, the tax deducted this
 * year, every payout with its TDS and status, and the year's statement; payout details one link away. Every figure is
 * the server's, asked for after the first paint.
 */
export function HostPayouts() {
  useTitle("Payouts");
  const painted = useAfterPaint();
  return (
    <Page
      title="Payouts"
      action={
        <Link href={HOST_PATHS.payoutDetails} className={buttonClasses("secondary")}>
          Payout details
        </Link>
      }
    >
      <PayoutsTile enabled={painted} />
      <div className="grid grid-cols-1 items-start gap-8 xl:cols-ended xl:gap-10">
        {/* Last on a phone: as long as the payouts are, so it arriving moves nothing above it. */}
        <div className="min-w-0 max-xl:order-1">
          <PayoutHistory enabled={painted} />
        </div>
        <div className="flex min-w-0 flex-col gap-8">
          <WhereTile enabled={painted} />
          <StatementTile enabled={painted} />
        </div>
      </div>
    </Page>
  );
}

/** Where payouts go (ADR 0040): the PAN and the UPI ID on file, as Payout details shows them, and the way to change them. */
function WhereTile({ enabled }: { enabled: boolean }) {
  const details = usePayoutDetails(enabled).data;
  const rows = details
    ? details.provider !== "razorpayx"
      ? [
          { label: "Name", value: details.payee?.name ?? "Not given yet" },
          { label: "Paid through", value: connectWords(details.account) },
        ]
      : [
          {
            label: "PAN",
            value: details.pan
              ? `${maskedPan(details.pan.last4)} · ${panWords(details.pan.state)}`
              : "Not given yet",
          },
          { label: "UPI ID", value: details.inUse ? details.inUse.vpa : "None in use yet" },
        ]
    : null;
  return (
    <section aria-labelledby="where-title" className="flex flex-col gap-2">
      <SectionHeader
        id="where-title"
        action={
          <Link
            href={HOST_PATHS.payoutDetails}
            className="text-small font-medium underline-offset-4 hover:underline"
          >
            Change
          </Link>
        }
      >
        Where payouts go
      </SectionHeader>
      <KeyValueList
        layout="split"
        divided
        items={(
          rows ??
          (region().country === "IN" ? ["PAN", "UPI ID"] : ["Name", "Paid through"]).map((label) => ({
            label,
            value: null,
          }))
        ).map((row) => [row.label, row.value ?? <SkeletonLine size="small" width="w-1/2" />])}
      />
    </section>
  );
}

const connectWords = (account: string | null | undefined) =>
  account === "ready" ? "Your Stripe account" : account ? "Stripe, not finished yet" : "Not set up yet";

const panWords = (state: string) =>
  state === "verified" ? "verified" : state === "rejected" ? "not accepted" : "being checked";
