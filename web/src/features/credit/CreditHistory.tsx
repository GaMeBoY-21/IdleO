import { Download } from "lucide-react";
import { useState } from "react";
import { Link, useSearch } from "wouter";
import { useHistory, useWallet, type HistoryEntry } from "@/api/queries";
import { useTopUps } from "@/api/top-ups";
import {
  downloadInvoice,
  useBillingDetails,
  useInvoices,
  useRefundRequests,
  type Invoice,
} from "@/api/wallet";
import { FRAME } from "@/components/shell/Layout";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { PageHeader, SectionHeader } from "@/components/ui/Headers";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";
import { dateFormat, region } from "@/lib/region";
import { dayOf } from "@/lib/days";
import { exactly, formatDayMonth } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { AddCredit } from "./AddCredit";
import { CreditCard } from "./CreditCard";
import { RefundTile } from "./RefundTile";
import { creditKind } from "./kinds";

const monthName = /* @__PURE__ */ dateFormat({ month: "long", year: "numeric" });

/** Kinds whose reference is a session: the row links to it. */
const SESSION_KINDS = ["session", "session_refund", "dispute_refund"];

/**
 * The renter's credit (web/DESIGN.md "Overview"): one card with what can be spent and Add credit beside it (ADR 0039), then
 * every movement of it, newest first, a month at a time, with each top-up's receipt on its own row and every document of a
 * month a click away. Billing details are Account's (Invoice details). It is a page load of its own (AppLink), with the
 * policy that lets Razorpay's Checkout run.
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
  const since = staleSince(wallet, history);
  // Sent here from renting a GPU that needed more credit ("Add ₹5.40 credit"): the way back, which finds it as it was left.
  const query = new URLSearchParams(useSearch());
  const next = query.get("next");
  const back = next !== null && next.startsWith("/start/") ? next : null;
  const topUps = useTopUps();
  // Whether Add credit has its height: known whether it's offered at all, and whether it asks for a state.
  const above = topUps !== "loading" && !details.isPending;
  // GST's: outside India, the provider asks for the address and tax number as the person pays (ADR 0066).
  const india = region().country === "IN";

  return (
    <div className={cn(FRAME, "flex flex-col gap-8 pt-4 pb-8 md:pt-6 md:pb-12")}>
      <PageHeader
        title="Credit"
        action={
          india ? (
            <Link href="/account/billing/" className={buttonClasses("secondary")}>
              Invoice details
            </Link>
          ) : undefined
        }
      />
      {back && (
        <Banner tone="info">
          {topUps === "held" ? (
            <>
              The GPU you picked and your answers are as you left them.{" "}
              <Link href={back} className="font-medium underline underline-offset-4">
                Go back to it
              </Link>
            </>
          ) : (
            // Its place is kept, unread, until it's known whether credit can be added.
            <span className={cn(topUps === "loading" && "invisible")}>
              Add the credit you need, then{" "}
              <Link href={back} className="font-medium underline underline-offset-4">
                go back to renting it
              </Link>
              . It&apos;s kept as you left it.
            </span>
          )}
        </Banner>
      )}
      {since !== null && <StaleNotice updatedAt={since} />}
      <CreditCard
        wallet={wallet}
        add={
          <AddCredit
            details={details}
            packs={wallet.data?.packs}
            returned={query.get("topup")}
            empty={wallet.data?.availablePaise === 0}
          />
        }
      />
      {/* Below Add credit, so it waits until that has its height. */}
      {above && <RefundTile wallet={wallet} refunds={refunds} />}
      {/* Drawn once what's above it has its height: on a phone, Add credit asks for a state only when none is saved, and
          the refund's row is there only with something to refund. */}
      {above && !refunds.isPending && (
        <section aria-labelledby="history-title" className="flex flex-col gap-2">
          <SectionHeader
            id="history-title"
            action={
              invoices.isError ? (
                <p role="alert" className="flex items-center gap-2 text-small text-ink-subtle">
                  We couldn&apos;t load your receipts.
                  <Button
                    variant="secondary"
                    busy={invoices.isFetching}
                    onClick={() => void invoices.refetch()}
                  >
                    Try again
                  </Button>
                </p>
              ) : undefined
            }
          >
            History
          </SectionHeader>
          {/* With its receipts, or knowing they failed: a receipt arriving later would widen its column and move the rows. */}
          {history.data && !invoices.isPending ? (
            <div className="flex flex-col gap-4">
              {history.data.pages[0]?.entries.length === 0 ? (
                <EmptyState title="No credit yet">Credit and charges show here.</EmptyState>
              ) : (
                <HistoryTable
                  entries={history.data.pages.flatMap((page) => page.entries)}
                  documents={invoices.data?.invoices ?? []}
                  complete={!history.hasNextPage}
                />
              )}
              {history.hasNextPage && history.data.pages[0]?.entries.length !== 0 && (
                <Button
                  variant="secondary"
                  className="self-center"
                  data-testid="show-more"
                  busy={history.isFetchingNextPage}
                  onClick={() => void history.fetchNextPage()}
                >
                  Show more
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
            // The table's shape: its heading row, a month's, then rows of 44 px, so nothing moves when it arrives.
            <div role="status" aria-label="Loading your credit history" className="flex flex-col">
              <div className="h-8 border-b border-hairline" />
              {[0, 1, 2, 3, 4].map((key) => (
                <div key={key} className="flex h-11 items-center gap-4 border-b border-hairline">
                  <SkeletonLine size="small" width="w-16" />
                  <SkeletonLine size="small" width="w-1/4" />
                  <span className="flex-1" />
                  <SkeletonLine size="small" width="w-16" />
                </div>
              ))}
            </div>
          )}
        </section>
      )}
    </div>
  );
}

/** One line of the history: a movement of credit, or a document that isn't a top-up's receipt (a month's invoice, a credit note). */
type Line =
  | { at: string; entry: HistoryEntry; receipt: Invoice | undefined }
  | { at: string; entry?: undefined; document: Invoice };

/**
 * The history as one table (Date, What, Session, Amount, Receipt), a month to a group, each with "Download all" when it has
 * documents. A top-up's receipt sits on its row; other documents are rows of their own, placed by when they were issued
 * (only within the months loaded, unless every page is).
 */
export function HistoryTable({
  entries,
  documents,
  complete,
}: {
  entries: HistoryEntry[];
  documents: Invoice[];
  complete: boolean;
}) {
  const receipts = new Map(documents.filter((doc) => doc.topUpId).map((doc) => [doc.topUpId!, doc]));
  const used = new Set<string>();
  const lines: Line[] = entries.map((entry) => {
    const receipt = entry.kind === "top_up" ? receipts.get(entry.reference.id) : undefined;
    if (receipt) {
      used.add(receipt.id);
    }
    return { at: entry.createdAt, entry, receipt };
  });
  const oldest = entries.at(-1)?.createdAt ?? "";
  for (const doc of documents) {
    if (!used.has(doc.id) && (complete || doc.issuedAt >= oldest)) {
      lines.push({ at: doc.issuedAt, document: doc });
    }
  }
  lines.sort((a, b) => (a.at < b.at ? 1 : a.at > b.at ? -1 : 0));
  const months: { key: string; lines: Line[] }[] = [];
  for (const line of lines) {
    const key = dayOf(line.at).slice(0, 7);
    if (months.at(-1)?.key !== key) {
      months.push({ key, lines: [] });
    }
    months.at(-1)!.lines.push(line);
  }

  return (
    <DataTable
      caption="Credit history, newest first, by month"
      columns={[
        { label: "Date", width: "w-16 md:w-28" },
        { label: "What" },
        { label: "Session", width: "w-28", wide: true },
        { label: "Amount", numeric: true, width: "w-20 md:w-32" },
        { label: "Receipt", width: "w-16 md:w-36", numeric: true },
      ]}
    >
      {months.map((month) => (
        <MonthRows key={month.key} lines={month.lines} />
      ))}
    </DataTable>
  );
}

function MonthRows({ lines }: { lines: Line[] }) {
  const documents = lines.flatMap((line) =>
    line.entry ? (line.receipt ? [line.receipt] : []) : [line.document],
  );
  return (
    <>
      <tr>
        <th scope="colgroup" colSpan={4} className="pt-6 pb-2 text-start text-small font-medium text-ink">
          {monthName(lines[0]!.at)}
        </th>
        <td className="pt-6 pb-2 text-end">
          {documents.length > 1 && <DownloadAll documents={documents} />}
        </td>
      </tr>
      {lines.map((line) =>
        line.entry ? (
          <EntryRow key={line.entry.id} entry={line.entry} receipt={line.receipt} />
        ) : (
          <DocumentRow key={line.document.id} document={line.document} />
        ),
      )}
    </>
  );
}

function When({ at }: { at: string }) {
  return (
    <DataCell className="whitespace-nowrap text-ink-subtle">
      <time dateTime={at} title={exactly(at)}>
        {formatDayMonth(at)}
      </time>
    </DataCell>
  );
}

/** One movement of credit: when, what, its session, the amount (credits marked +, charges −) and its receipt. */
function EntryRow({ entry, receipt }: { entry: HistoryEntry; receipt: Invoice | undefined }) {
  const credit = entry.direction === "credit";
  const session = SESSION_KINDS.includes(entry.reference.type) ? `/session/?id=${entry.reference.id}` : null;
  return (
    <DataRow>
      <When at={entry.createdAt} />
      <DataCell className="text-ink">
        {/* On a phone the Session column is folded away, so what it was is the link. */}
        {session ? (
          <Link
            href={session}
            className="underline-offset-4 hover:underline md:no-underline md:hover:no-underline"
          >
            {creditKind(entry.kind)}
          </Link>
        ) : (
          creditKind(entry.kind)
        )}
      </DataCell>
      <DataCell className="hidden md:table-cell">
        {session && (
          <Link href={session} className="text-ink-subtle underline-offset-4 hover:text-ink hover:underline">
            Open
          </Link>
        )}
      </DataCell>
      <DataCell
        numeric
        className={cn("whitespace-nowrap", credit ? "font-medium text-ink" : "text-ink-muted")}
      >
        <span className="sr-only">{credit ? "Added" : "Taken"} </span>
        <span aria-hidden="true">{credit ? "+" : "−"}</span>
        <Money paise={entry.amountPaise} />
      </DataCell>
      <DataCell numeric>{receipt && <DownloadOne document={receipt} label="Receipt" />}</DataCell>
    </DataRow>
  );
}

/** A document that isn't one row's receipt: a month's invoice for sessions, a credit note for a refund. */
function DocumentRow({ document }: { document: Invoice }) {
  return (
    <DataRow>
      <When at={document.issuedAt} />
      <DataCell className="text-ink">{document.title}</DataCell>
      <DataCell className="hidden md:table-cell" />
      <DataCell numeric className="whitespace-nowrap text-ink-subtle">
        <Money paise={document.totalPaise} />
      </DataCell>
      <DataCell numeric>
        <DownloadOne document={document} label="Download" />
      </DataCell>
    </DataRow>
  );
}

/** A document's PDF, fetched with the renter's token only when it's asked for. */
function DownloadOne({ document, label }: { document: Invoice; label: string }) {
  const [state, setState] = useState<"idle" | "busy" | "failed">("idle");
  const [problem, setProblem] = useState("");
  const download = async () => {
    setState("busy");
    try {
      await downloadInvoice(document);
      setState("idle");
    } catch (error) {
      setProblem(problemMessage(error));
      setState("failed");
    }
  };
  return (
    <>
      <Button
        variant="quiet"
        busy={state === "busy"}
        data-testid="download-document"
        aria-label={`Download ${document.title.toLowerCase()} ${document.number}`}
        onClick={() => void download()}
      >
        {state !== "busy" && <Download aria-hidden="true" className="size-4" strokeWidth={1.75} />}
        <span className="max-md:sr-only">{label}</span>
      </Button>
      {state === "failed" && (
        <span role="alert" className="block text-caption text-danger">
          {problem}
        </span>
      )}
    </>
  );
}

/** Every document of a month, one after another. */
function DownloadAll({ documents }: { documents: Invoice[] }) {
  const [state, setState] = useState<"idle" | "busy" | "failed">("idle");
  const download = async () => {
    setState("busy");
    try {
      for (const document of documents) {
        await downloadInvoice(document);
      }
      setState("idle");
    } catch {
      setState("failed");
    }
  };
  return (
    <Button variant="secondary" busy={state === "busy"} onClick={() => void download()}>
      {state !== "busy" && <Download aria-hidden="true" className="size-4" strokeWidth={1.75} />}
      {state === "failed" ? "Try again" : "Download all"}
    </Button>
  );
}
