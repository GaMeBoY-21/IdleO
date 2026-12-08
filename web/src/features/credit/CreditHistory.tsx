import type { ReactNode } from "react";
import { PageTitle, SectionHeader } from "@/components/ui/Headers";
import { Link, useSearch } from "wouter";
import { Banner } from "@/components/ui/Banner";
import { useHistory, useWallet, type HistoryEntry } from "@/api/queries";
import { Page } from "@/components/shell/AppShell";
import { RailColumns } from "@/components/shell/Layout";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { useBillingDetails, useInvoices, useRefundRequests } from "@/api/wallet";
import { useAfterPaint } from "@/lib/after-first-screen";
import { AddCredit } from "./AddCredit";
import { BillingDetailsTile } from "./BillingDetailsTile";
import { CreditCard } from "./CreditCard";
import { Documents } from "./Documents";
import { RefundTile } from "./RefundTile";
import { creditKind } from "./kinds";
import { useWide } from "@/lib/media";
import { region } from "@/lib/region";
import { useTitle } from "@/lib/title";

const ROW = "flex h-11 items-center gap-4 border-b border-hairline";

/**
 * The renter's credit, big, the way to add more (ADR 0039), then every movement of it, newest first, a page at a time,
 * and the documents for it. It is a page load of its own (AppLink), with the policy that lets Razorpay's Checkout run.
 */
export function CreditHistory() {
  useTitle("Credit");
  const wallet = useWallet();
  const painted = useAfterPaint();
  // After the paint, like everything but the credit itself: a request started before it competes with the scripts
  // the paint waits for (ADR 0018).
  const history = useHistory(painted);
  const details = useBillingDetails(painted);
  const invoices = useInvoices(painted);
  const refunds = useRefundRequests(painted);
  const entries = history.data?.pages.flatMap((page) => page.entries);
  const since = staleSince(wallet, history);
  const wide = useWide();
  const Frame = wide ? Rail : Narrow;
  // Sent here from a booking that needed more credit ("Add ₹5.40 credit"): the way back, which finds it as it was left.
  const query = new URLSearchParams(useSearch());
  const next = query.get("next");
  const back = next !== null && next.startsWith("/book/") ? next : null;

  return (
    <Frame
      title="Credit"
      // Billing details come before paying (web/DESIGN.md "Credit"): the state they name decides the invoice, so it's
      // asked first, and Pay without it opens it rather than sitting there disabled.
      summary={
        <>
          <CreditCard wallet={wallet} wide={wide} />
          {/* GST's: outside India, the provider asks for the address and tax number as the person pays (ADR 0066). */}
          {region().country === "IN" && <BillingDetailsTile details={details} />}
          <AddCredit details={details} packs={wallet.data?.packs} returned={query.get("topup")} />
        </>
      }
      more={<RefundTile wallet={wallet} refunds={refunds} />}
      documents={<Documents invoices={invoices} />}
    >
      {back && (
        <Banner tone="info">
          Add the credit you need, then{" "}
          <Link href={back} className="font-medium underline underline-offset-4">
            go back to your booking
          </Link>
          . It&apos;s kept as you left it.
        </Banner>
      )}
      {since !== null && <StaleNotice updatedAt={since} />}
      <section aria-labelledby="history-title" className="flex flex-col gap-1">
        <SectionHeader id="history-title">History</SectionHeader>
        {entries ? (
          <div className="flex flex-col gap-4">
            {entries.length === 0 ? (
              <EmptyState title="No credit yet">
                Credit you receive, and what your sessions are charged, will be listed here.
              </EmptyState>
            ) : (
              <DataTable
                caption="Credit history, newest first"
                columns={[{ label: "What" }, { label: "When" }, { label: "Amount", numeric: true }]}
              >
                {entries.map((entry) => (
                  <HistoryRow key={entry.id} entry={entry} />
                ))}
              </DataTable>
            )}
            {history.hasNextPage && (
              <Button
                variant="ghost"
                className="self-center"
                busy={history.isFetchingNextPage}
                onClick={() => void history.fetchNextPage()}
              >
                Show older
              </Button>
            )}
            {history.isFetchNextPageError && (
              <p className="text-small text-danger" role="alert">
                We couldn&apos;t load older entries. Try again.
              </p>
            )}
          </div>
        ) : history.isError ? (
          <ErrorState
            error={history.error}
            what="your credit history"
            onRetry={() => void history.refetch()}
            retrying={history.isFetching}
          />
        ) : (
          // The table's shape: its heading row, then rows of 44 px, so nothing moves when it arrives.
          <div role="status" aria-label="Loading your credit history" className="flex flex-col">
            <div className="h-8 border-b border-hairline" />
            {[0, 1, 2, 3].map((key) => (
              <div key={key} className={ROW}>
                <SkeletonLine size="small" width="w-1/3" />
                <span className="flex-1" />
                <SkeletonLine size="small" width="w-1/6" />
              </div>
            ))}
          </div>
        )}
      </section>
    </Frame>
  );
}

interface FrameProps {
  title: string;
  summary: ReactNode;
  more: ReactNode;
  documents: ReactNode;
  children: ReactNode;
}

/** On a phone: the balance and Add credit first, then the documents and the history, then the rest. */
function Narrow({ title, summary, more, documents, children }: FrameProps) {
  return (
    <Page title={title}>
      {summary}
      {documents}
      {children}
      {more}
    </Page>
  );
}

/**
 * From 768 px: the balance in the left rail's raised card, Add credit, billing details and refunds under it, and the
 * documents and history beside it (web/DESIGN.md "Laptop layout"). On a phone the balance is the first block of the
 * page, under its title.
 */
function Rail({ title, summary, more, documents, children }: FrameProps) {
  return (
    <RailColumns
      fit={false}
      left={
        <>
          {summary}
          {more}
        </>
      }
      right={
        <>
          <PageTitle hidden>{title}</PageTitle>
          {documents}
          {children}
        </>
      }
    />
  );
}

/** One movement of credit, a row: what it was (a session's is the link to it), when, and the amount. */
function HistoryRow({ entry }: { entry: HistoryEntry }) {
  const credit = entry.direction === "credit";
  const isSession = ["session", "session_refund", "dispute_refund"].includes(entry.reference.type);
  return (
    <DataRow>
      <DataCell className="text-ink">
        {isSession ? (
          <Link href={`/session/?id=${entry.reference.id}`} className="underline-offset-4 hover:underline">
            {creditKind(entry.kind)}
          </Link>
        ) : (
          creditKind(entry.kind)
        )}
      </DataCell>
      <DataCell className="whitespace-nowrap text-ink-subtle">
        <RelativeTime value={entry.createdAt} />
      </DataCell>
      <DataCell numeric className="whitespace-nowrap text-ink">
        <span className="sr-only">{credit ? "Added" : "Taken"} </span>
        <span aria-hidden="true">{credit ? "+" : "−"}</span>
        <Money paise={entry.amountPaise} />
      </DataCell>
    </DataRow>
  );
}
