import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { RelativeTime } from "@/components/ui/Time";
import { formatMoney } from "@/lib/money";
import { exactly } from "@/lib/time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminReviewMinute } from "./api";
import { AdminPage, Cell, Empty, Id, PagedView, Row, RowLink, SmallSelect, Table, countOf } from "./ui";
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

const COLUMNS = ["Session", "Minute", "Why", "Price", "Queued", "Decision", ""];

/** Why a minute is in the queue, in words. */
const WHY: Record<string, string> = {
  agent_only: "Only the agent reported it",
  lease_only: "Only the lease saw it",
  over_limit: "Past the cap or the credit",
  late_report: "Reported too late",
};

/**
 * The review queue (ADR 0017, ADR 0027): minutes only one witness saw, or that the cap or the credit couldn't pay for,
 * oldest first. Each is charged, as a settlement of its own within the cap and the credit, or waived; once.
 */
export function Review() {
  const client = useQueryClient();
  const [state, setState] = useListParam("state", "open");
  const view = useListView();
  const [deciding, setDeciding] = useState<{ minute: AdminReviewMinute; charge: boolean } | null>(null);
  const minutes = useInfiniteQuery({
    queryKey: [ADMIN, "review", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/review-minutes", {
          params: { query: { state, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Review queue" count={countOf(minutes, (page) => page.minutes)}>
      <div className="list-head">
        <div className="flex">
          <SmallSelect
            label="Show"
            value={state}
            onChange={setState}
            options={[
              ["open", "Waiting for a decision"],
              ["decided", "Decided"],
              ["all", "All"],
            ]}
          />
        </div>
        <ListBar
          list="review-minutes"
          filters={{ state: "state" }}
          extra={state === "all" ? {} : { state }}
          tags={false}
        />
      </div>
      <PagedView
        query={minutes}
        what="the review queue"
        items={(page) => page.minutes}
        empty={
          <Empty title={state === "open" ? "Nothing to review" : "No minutes here"}>
            {state === "open"
              ? "Minutes only one witness saw, once their session closes."
              : "Decided minutes show here, with who decided and why."}
          </Empty>
        }
      >
        {(rows) => (
          <Table
            caption="Minutes in review"
            list="review-minutes"
            sorts={{ Minute: "minuteAt", Why: "reason", Queued: "queuedAt" }}
            columns={COLUMNS}
          >
            {rows.map((minute) => (
              <Row key={`${minute.sessionId}:${minute.minuteIndex}`}>
                <Cell>
                  <RowLink href={`/admin/sessions/?id=${minute.sessionId}`}>
                    <Id value={minute.sessionId} />
                  </RowLink>
                </Cell>
                <Cell className="tabular">
                  <span title={exactly(minute.minuteAt)}>
                    {minute.minuteIndex}
                    {minute.attempt === null ? "" : `, attempt ${minute.attempt}`}
                  </span>
                </Cell>
                <Cell>{WHY[minute.reason] ?? minute.reason}</Cell>
                <Cell className="tabular">
                  {minute.pricePaisePerMin == null
                    ? "—"
                    : formatMoney(minute.pricePaisePerMin, minute.currency)}
                </Cell>
                <Cell>
                  <RelativeTime value={minute.queuedAt} />
                </Cell>
                <Cell>
                  {minute.resolution ? (
                    <span className="flex flex-col gap-1">
                      <StatusChip size="sm" domain="minute" state={minute.resolution} />
                      <span className="text-caption text-ink-subtle">
                        {minute.resolutionReason}, {minute.resolvedBy}
                      </span>
                    </span>
                  ) : (
                    "—"
                  )}
                </Cell>
                <Cell>
                  {minute.resolution === null && (
                    <span className="flex gap-1">
                      <ActionButton
                        data-testid="charge"
                        permission="review.charge"
                        variant="secondary"
                        onClick={() => setDeciding({ minute, charge: true })}
                      >
                        Charge
                        <span className="sr-only">
                          {" "}
                          minute {minute.minuteIndex} of session {minute.sessionId}
                        </span>
                      </ActionButton>
                      <ActionButton
                        data-testid="waive"
                        permission="review.waive"
                        variant="secondary"
                        onClick={() => setDeciding({ minute, charge: false })}
                      >
                        Waive
                        <span className="sr-only">
                          {" "}
                          minute {minute.minuteIndex} of session {minute.sessionId}
                        </span>
                      </ActionButton>
                    </span>
                  )}
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
      {deciding !== null && (
        <ActionSheet
          open
          onOpenChange={(next) => !next && setDeciding(null)}
          record={deciding.minute}
          title={
            deciding.charge
              ? `Charge minute ${deciding.minute.minuteIndex}?`
              : `Waive minute ${deciding.minute.minuteIndex}?`
          }
          change={
            deciding.charge
              ? `The renter is charged ${deciding.minute.pricePaisePerMin == null ? "its attempt's price" : formatMoney(deciding.minute.pricePaisePerMin, deciding.minute.currency)} for it, as a settlement of its own, and the host earns its share. Refused past the session's spending cap or the renter's credit.`
              : "It's never charged, and no money moves."
          }
          confirm={deciding.charge ? "Charge the minute" : "Waive the minute"}
          onConfirm={async (reason) => {
            const path = {
              params: {
                path: { sessionId: deciding.minute.sessionId, minuteIndex: deciding.minute.minuteIndex },
              },
              body: { reason },
            };
            await adminData(
              deciding.charge
                ? adminApi.POST("/admin/v1/review-minutes/{sessionId}/{minuteIndex}/charge", path)
                : adminApi.POST("/admin/v1/review-minutes/{sessionId}/{minuteIndex}/waive", path),
            );
            await client.invalidateQueries({ queryKey: [ADMIN] });
          }}
        />
      )}
    </AdminPage>
  );
}
