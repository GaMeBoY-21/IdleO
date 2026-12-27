import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { useSearch } from "wouter";
import { Money } from "@/components/ui/Money";
import { RelativeTime } from "@/components/ui/Time";
import { formatMoney, parseMoney, moneyInput, currencySign } from "@/lib/money";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminCreditRefund } from "./api";
import { refundProblem } from "./rules";
import { AdminPage, Cell, Empty, Id, PagedView, Row, SmallField, SmallSelect, Table, countOf } from "./ui";
import { ListAndRecord } from "./Split";
import { ActionButton } from "./permissions";
import { PlainRecord } from "./Records";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

/**
 * Refunds of bought credit (ADR 0039): requests waiting for an answer, oldest first, each with what the renter can have
 * back now; approve an amount (at most that), which reserves the credit at once and refunds it to the payments it came
 * from, newest first, or decline with a reason the renter reads.
 */
export function Refunds() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Refund"
      list={<RefundList />}
      record={(open) => (
        <PlainRecord
          title="Refund"
          back="/admin/refunds/"
          backLabel="← All refunds"
          page="refund"
          id={open}
          read={() => adminData(adminApi.GET("/admin/v1/refunds/{id}", { params: { path: { id: open } } }))}
        />
      )}
    />
  );
}

function RefundList() {
  const client = useQueryClient();
  const [status, setStatus] = useListParam("status", "requested");
  const view = useListView();
  const [acting, setActing] = useState<{ refund: AdminCreditRefund; approve: boolean } | null>(null);
  const [rupees, setRupees] = useState("");
  const refunds = useInfiniteQuery({
    queryKey: [ADMIN, "refunds", status, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/refunds", {
          params: { query: { status, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  const close = () => {
    setActing(null);
    setRupees("");
  };
  return (
    <AdminPage title="Refunds" count={countOf(refunds, (page) => page.refunds)}>
      <div className="list-head">
        <div className="flex">
          <SmallSelect
            label="Show"
            value={status}
            onChange={setStatus}
            options={[
              ["requested", "Waiting for an answer"],
              ["refunding", "On their way"],
              ["refunded", "Refunded"],
              ["failed", "Failed"],
              ["declined", "Declined"],
              ["all", "All"],
            ]}
          />
        </div>
        <ListBar list="refunds" filters={{ status: "status" }} />
      </div>
      <PagedView
        query={refunds}
        what="the refunds"
        items={(page) => page.refunds}
        empty={<Empty title="Nothing here">Renters ask from Credit. Each also appears in Tickets.</Empty>}
      >
        {(rows) => (
          <Table
            caption="Refunds of bought credit"
            list="refunds"
            sorts={{ Asked: "requestedAt", State: "status" }}
            columns={["Asked", "Renter", "Why", "Asked for", "Can have back", "State", "Parts", ""]}
          >
            {rows.map((refund) => (
              <Row key={refund.id}>
                <Cell>
                  <RelativeTime value={refund.requestedAt} />
                  {refund.ticketNumber != null && (
                    <span className="block text-caption text-ink-subtle">message #{refund.ticketNumber}</span>
                  )}
                </Cell>
                <Cell>
                  <Id value={refund.userId} page="user" />
                </Cell>
                <Cell>{refund.cause === "deletion" ? "Account deletion" : (refund.note ?? "—")}</Cell>
                <Cell>
                  {refund.requestedPaise != null ? (
                    <Money paise={refund.requestedPaise} currency={refund.currency} />
                  ) : (
                    "All of it"
                  )}
                </Cell>
                <Cell>
                  <Money paise={refund.refundablePaise} currency={refund.currency} />
                </Cell>
                <Cell>
                  <StatusChip size="sm" domain="refund" state={refund.status} />
                  {refund.decision && (
                    <span className="block text-caption text-ink-subtle">{refund.decision}</span>
                  )}
                </Cell>
                <Cell>
                  {refund.parts.length === 0 ? (
                    "—"
                  ) : (
                    <ul className="flex flex-col gap-1 text-caption">
                      {refund.parts.map((part) => (
                        <li key={part.id}>
                          <Money paise={part.amountPaise} currency={refund.currency} /> to{" "}
                          <span className="tabular">{part.paymentId}</span>: {part.status}
                          {part.failureReason ? ` (${part.failureReason})` : ""}
                        </li>
                      ))}
                    </ul>
                  )}
                </Cell>
                <Cell>
                  {refund.status === "requested" && (
                    <div className="flex gap-1">
                      <ActionButton
                        data-testid="approve"
                        permission="refunds.approve"
                        variant="quiet"
                        onClick={() => {
                          setRupees(
                            moneyInput(
                              Math.min(
                                refund.requestedPaise ?? refund.refundablePaise,
                                refund.refundablePaise,
                              ),
                              refund.currency,
                            ),
                          );
                          setActing({ refund, approve: true });
                        }}
                      >
                        Approve<span className="sr-only"> refund for {refund.userId}</span>
                      </ActionButton>
                      <ActionButton
                        data-testid="decline"
                        permission="refunds.decline"
                        variant="quiet"
                        onClick={() => setActing({ refund, approve: false })}
                      >
                        Decline<span className="sr-only"> refund for {refund.userId}</span>
                      </ActionButton>
                    </div>
                  )}
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
      <ActionSheet
        open={acting?.approve === true}
        onOpenChange={(next) => !next && close()}
        record={acting?.refund}
        typed={acting?.refund.id.slice(0, 8)}
        title="Refund this bought credit?"
        change={
          acting ? (
            <>
              The renter can have back at most{" "}
              {formatMoney(acting.refund.refundablePaise, acting.refund.currency)} now: bought credit not held
              for a session. It leaves their credit at once and goes back to the payments it came from, the
              newest first, never anywhere else; it comes back if the payment provider can&apos;t refund it.
            </>
          ) : null
        }
        confirm="Refund"
        extra={
          <SmallField
            name="amount"
            label={`Amount in ${currencySign(acting?.refund.currency)}`}
            value={rupees}
            onChange={setRupees}
            inputMode="decimal"
          />
        }
        onConfirm={async (reason) => {
          const paise = parseMoney(rupees, acting!.refund.currency);
          const problem = refundProblem(
            paise,
            acting!.refund.refundablePaise,
            acting!.refund.currency,
            "the bought credit they can have back now",
          );
          if (problem !== null || paise === null) {
            throw new SheetProblem(problem ?? "Give an amount.");
          }
          await adminData(
            adminApi.POST("/admin/v1/refunds/{id}/approve", {
              params: { path: { id: acting!.refund.id } },
              body: { amountPaise: paise, reason },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
      <ActionSheet
        open={acting?.approve === false}
        onOpenChange={(next) => !next && close()}
        record={acting?.refund}
        title="Decline this refund?"
        change="No money moves; the credit stays with the renter. They read your reason."
        confirm="Decline"
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/refunds/{id}/decline", {
              params: { path: { id: acting!.refund.id } },
              body: { reason },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </AdminPage>
  );
}
