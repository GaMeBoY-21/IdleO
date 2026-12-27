import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { useSearch } from "wouter";
import { Money } from "@/components/ui/Money";
import { RelativeTime } from "@/components/ui/Time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminPaymentMismatch } from "./api";
import { downloadAdminInvoice } from "./Invoices";
import {
  AdminPage,
  Cell,
  Empty,
  Id,
  PagedView,
  QueryView,
  Row,
  Section,
  SmallField,
  SmallSelect,
  Table,
} from "./ui";
import { ListAndRecord } from "./Split";
import { ActionButton } from "./permissions";
import { PaymentRecord } from "./Records";
import { ListBar } from "./Lists";
import { ListScope, useListParams, useListQuery, useListView, useDraft } from "./listView";

const MISMATCH_COLUMNS = ["Found", "Kind", "Razorpay's id", "Renter", "Ours", "Razorpay's", "Detail", ""];

/** What each kind of disagreement means, for the admin who has to put it right (docs/runbooks/payments.md). */
export const MISMATCH_WORDS: Record<string, string> = {
  missing_ours: "Razorpay has it; we don't",
  missing_theirs: "We have it; Razorpay doesn't",
  amount: "A different amount",
  status: "A different state",
  captured_not_credited: "Captured, not credited",
  authorized_not_captured: "Authorised, not captured",
};

/**
 * Payments (ADR 0039): top-ups found by the renter's id, the top-up's, or Razorpay's order or payment id; and the
 * reconciliation of Razorpay against the ledger, its last runs and what it found, a day run again now, and an item
 * accepted with a reason once it's been looked into.
 */
export function Payments() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Payment"
      list={<PaymentSearch />}
      record={(open) => (
        <AdminPage title="Payment" trail={[{ label: "Payments", href: "/admin/payments/" }]}>
          <PaymentRecord id={open} />
        </AdminPage>
      )}
    />
  );
}

function PaymentSearch() {
  return (
    <AdminPage title="Payments">
      <Search />
      <ListScope.Provider value="recon">
        <Reconciliation />
      </ListScope.Provider>
    </AdminPage>
  );
}

function Search() {
  const [{ query: asked }, setAsked] = useListParams({ query: "" });
  const [typed, setTyped] = useDraft(asked);
  const view = useListView();
  const found = useInfiniteQuery({
    queryKey: [ADMIN, "payments", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/payments", {
          params: {
            query: {
              ...(asked ? { query: asked } : {}),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
    enabled: asked !== "" || view.tag !== undefined,
  });
  return (
    <Section title="Find a payment">
      <div className="list-head">
        <FilterBar onSubmit={() => setAsked({ query: typed.trim() })}>
          <SmallField
            label="Renter's id, top-up id, order or payment id"
            name="query"
            value={typed}
            onChange={setTyped}
            width="w-96"
          />
        </FilterBar>
        <ListBar
          list="payments"
          extra={asked ? { [/^[0-9a-f-]{36}$/i.test(asked) ? "id" : "razorpay"]: asked } : {}}
        />
      </div>
      {asked === "" && view.tag === undefined ? (
        <Empty title="Look a payment up">
          Give a renter&apos;s id, or Razorpay&apos;s order or payment id.
        </Empty>
      ) : (
        <PagedView
          query={found}
          what="the payments"
          items={(page) => page.payments}
          empty={<Empty title="No top-up matches" />}
        >
          {(rows) => (
            <Table
              caption="Top-ups"
              list="payments"
              sorts={{ Ordered: "createdAt", Amount: "amount", State: "status" }}
              columns={[
                "Ordered",
                "Renter",
                "Amount",
                "State",
                "Razorpay",
                "Method",
                "Credited by",
                "Document",
              ]}
            >
              {rows.map((payment) => (
                <Row key={payment.id}>
                  <Cell>
                    <RelativeTime value={payment.createdAt} />
                  </Cell>
                  <Cell>
                    <Id value={payment.userId} page="user" />
                  </Cell>
                  <Cell>
                    <Money paise={payment.amountPaise} currency={payment.currency} />
                  </Cell>
                  <Cell>
                    <StatusChip size="sm" domain="payment" state={payment.status} />
                    {payment.failureReason && (
                      <span className="block text-caption text-ink-subtle">{payment.failureReason}</span>
                    )}
                  </Cell>
                  <Cell>
                    <span className="block tabular">{payment.orderId}</span>
                    {payment.paymentId && <span className="block tabular">{payment.paymentId}</span>}
                  </Cell>
                  <Cell>
                    {payment.method ?? "—"}
                    {payment.cardNetwork && ` ${payment.cardNetwork}`}
                    {payment.cardLast4 && ` ·${payment.cardLast4}`}
                  </Cell>
                  <Cell>{payment.creditedBy ?? "—"}</Cell>
                  <Cell>
                    {payment.invoiceId && payment.invoiceNumber ? (
                      <ActionButton
                        permission="invoices.pdf.read"
                        variant="quiet"
                        onClick={() => void downloadAdminInvoice(payment.invoiceId!, payment.invoiceNumber!)}
                      >
                        {payment.invoiceNumber}
                      </ActionButton>
                    ) : (
                      "—"
                    )}
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
        </PagedView>
      )}
    </Section>
  );
}

function Reconciliation() {
  const client = useQueryClient();
  const [state, setState] = useState("open");
  const [running, setRunning] = useState(false);
  const [day, setDay] = useState("");
  const [accepting, setAccepting] = useState<AdminPaymentMismatch | null>(null);
  const view = useListView();
  const reconciliation = useListQuery(
    [ADMIN, "payment-reconciliation", state, view],
    "mismatches",
    (cursor?: string) =>
      adminData(
        adminApi.GET("/admin/v1/payments/reconciliation", {
          params: { query: { state, ...view, ...(cursor ? { cursor } : {}) } },
        }),
      ),
  );
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN] });
  return (
    <Section
      title="Razorpay against the ledger"
      action={
        <ActionButton
          data-testid="run-a-day-now"
          permission="reconciliation.run"
          variant="secondary"
          onClick={() => setRunning(true)}
        >
          Run a day now
        </ActionButton>
      }
    >
      <div className="list-head">
        <div className="flex">
          <SmallSelect
            label="Show"
            value={state}
            onChange={setState}
            options={[
              ["open", "Open"],
              ["fixed", "Fixed by a later run"],
              ["accepted", "Accepted"],
              ["all", "All"],
            ]}
          />
        </div>
        <ListBar list="payment-mismatches" tags={false} extra={state === "all" ? {} : { state }} />
      </div>
      <QueryView query={reconciliation} what="the reconciliation">
        {(found) => (
          <>
            {found.mismatches.length === 0 ? (
              <Empty title={state === "open" ? "Nothing open" : "Nothing here"}>
                Checked against the ledger nightly at 03:15 IST.
              </Empty>
            ) : (
              <Table
                caption="What disagrees"
                list="payment-mismatches"
                sorts={{ Found: "lastFoundAt", Kind: "kind" }}
                columns={MISMATCH_COLUMNS}
              >
                {found.mismatches.map((item) => (
                  <Row key={item.id}>
                    <Cell>
                      <RelativeTime value={item.lastFoundAt} />
                    </Cell>
                    <Cell>
                      <StatusChip
                        size="sm"
                        domain="mismatch"
                        state={item.state}
                        label={MISMATCH_WORDS[item.kind] ?? item.kind}
                      />
                    </Cell>
                    <Cell className="tabular">{item.subject}</Cell>
                    <Cell>{item.userId ? <Id value={item.userId} page="user" /> : "—"}</Cell>
                    <Cell>
                      {item.ourPaise != null ? <Money paise={item.ourPaise} currency={item.currency} /> : "—"}{" "}
                      {item.ourStatus ?? ""}
                    </Cell>
                    <Cell>
                      {item.theirPaise != null ? (
                        <Money paise={item.theirPaise} currency={item.currency} />
                      ) : (
                        "—"
                      )}{" "}
                      {item.theirStatus ?? ""}
                    </Cell>
                    <Cell>
                      {item.detail}
                      {item.closeReason && (
                        <span className="block text-caption text-ink-subtle">
                          {item.closedBy}: {item.closeReason}
                        </span>
                      )}
                    </Cell>
                    <Cell>
                      {item.state === "open" && (
                        <ActionButton
                          data-testid="accept"
                          permission="reconciliation.accept"
                          variant="quiet"
                          onClick={() => setAccepting(item)}
                        >
                          Accept<span className="sr-only"> {item.subject}</span>
                        </ActionButton>
                      )}
                    </Cell>
                  </Row>
                ))}
              </Table>
            )}
            <h3 className="pt-4 text-small font-semibold">Days checked</h3>
            <Table
              caption="Runs"
              name="payment-runs"
              columns={["Day", "Asked by", "Payments", "Refunds", "Found", "Open after", "Finished"]}
            >
              {found.runs.map((run) => (
                <Row key={run.id}>
                  <Cell className="tabular">{run.day}</Cell>
                  <Cell>{run.trigger}</Cell>
                  <Cell className="tabular">{run.payments ?? "—"}</Cell>
                  <Cell className="tabular">{run.refunds ?? "—"}</Cell>
                  <Cell className="tabular">{run.found ?? "—"}</Cell>
                  <Cell className="tabular">{run.open ?? "—"}</Cell>
                  <Cell>
                    {run.failure ? (
                      <span className="text-danger">{run.failure}</span>
                    ) : run.finishedAt ? (
                      <RelativeTime value={run.finishedAt} />
                    ) : (
                      "running"
                    )}
                  </Cell>
                </Row>
              ))}
            </Table>
          </>
        )}
      </QueryView>
      <ActionSheet
        open={running}
        onOpenChange={setRunning}
        title="Compare a day with Razorpay now?"
        change="Compares that day's Razorpay payments and refunds with the ledger. Only an uncredited captured payment moves money. Safe to run again."
        confirm="Run it"
        extra={<SmallField label="Day in India, empty for today" takes="day" value={day} onChange={setDay} />}
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/payments/reconciliation", {
              body: { reason, ...(day.trim() ? { day: day.trim() } : {}) },
            }),
          );
          await refresh();
        }}
      />
      <ActionSheet
        open={accepting !== null}
        onOpenChange={(next) => !next && setAccepting(null)}
        record={accepting ?? undefined}
        title="Accept this disagreement?"
        change={
          accepting ? (
            <>
              {MISMATCH_WORDS[accepting.kind] ?? accepting.kind} on {accepting.subject}: {accepting.detail} It
              closes the item; a later run that finds it again leaves it accepted. Say what you did about it.
            </>
          ) : null
        }
        confirm="Accept"
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/payments/mismatches/{id}/accept", {
              params: { path: { id: accepting!.id } },
              body: { reason },
            }),
          );
          await refresh();
        }}
      />
    </Section>
  );
}
