import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { word } from "./words";
import { KeyValueList } from "@/components/ui/KeyValues";
import { StatusChip } from "@/components/ui/StatusChip";
import { useState, type ReactNode } from "react";
import { Link, useSearch } from "wouter";
import { Money } from "@/components/ui/Money";
import { Moment, RelativeTime } from "@/components/ui/Time";
import { formatMoney, parseMoney, currencySign } from "@/lib/money";
import { reasonTitle } from "@/lib/reports";
import { exactly, formatDateTime } from "@/lib/time";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import {
  ADMIN,
  adminApi,
  adminData,
  type AdminDispute,
  type AdminDisputeSummary,
  type AdminUsage,
} from "./api";
import { RECORDS } from "./recordQueries";
import { refundProblem, witnessSummary } from "./rules";
import { SessionLog } from "./SessionLog";
import {
  AdminPage,
  Cell,
  Empty,
  Id,
  PagedView,
  QueryView,
  Row,
  RowLink,
  Section,
  SmallField,
  SmallSelect,
  Table,
  Timeline,
  countOf,
} from "./ui";
import { ListAndRecord } from "./Split";
import { ActionButton, useCan } from "./permissions";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

/**
 * Reports (ADR 0028, ADR 0039): the renters' reports on their sessions, open ones first and the oldest first. One opens
 * with the session's timeline, its minutes as both witnesses saw them, what it cost and who kept what, the rating, its
 * log (read with a reason, audited) and the host's record; it's resolved once, with a refund (free credit that never
 * expires, out of the platform's commission first, then the host's share) or without, a reason the renter reads, and,
 * if the host was at fault, a flag on the host's record.
 */
export function Disputes() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Report"
      list={<DisputeQueue />}
      record={(open) => <DisputeRecord id={open} />}
    />
  );
}

const stateWords = (dispute: Pick<AdminDisputeSummary, "state">) =>
  dispute.state === "open" ? "Open" : dispute.state === "refunded" ? "Refunded" : "No refund";

function StatePill({ dispute }: { dispute: Pick<AdminDisputeSummary, "state"> }) {
  return <StatusChip size="sm" domain="report" state={dispute.state} label={stateWords(dispute)} />;
}

function DisputeQueue() {
  const [state, setState] = useListParam("state", "all");
  const view = useListView();
  const disputes = useInfiniteQuery({
    queryKey: [ADMIN, "disputes", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/disputes", {
          params: { query: { state, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Reports" count={countOf(disputes, (page) => page.disputes)}>
      <div className="flex flex-wrap gap-2">
        <ListBar list="reports" extra={state === "all" ? {} : { open: String(state === "open") }} />
        <SmallSelect
          label="Show"
          value={state}
          onChange={setState}
          options={[
            ["all", "Open first, then resolved"],
            ["open", "Open only"],
            ["resolved", "Resolved"],
          ]}
        />
      </div>
      <PagedView
        query={disputes}
        what="the reports"
        items={(page) => page.disputes}
        empty={
          <Empty title={state === "resolved" ? "Nothing resolved yet" : "No reports to answer"}>
            Oldest first. Answer each within 2 days.
          </Empty>
        }
      >
        {(rows) => (
          <Table
            caption="Reports"
            list="reports"
            sorts={{ Sent: "createdAt" }}
            columns={["Report", "State", "Reason", "Session", "Renter", "Sent", "Refund", ""]}
          >
            {rows.map((dispute) => (
              <Row key={dispute.id}>
                <Cell>
                  <Id value={dispute.id} page="report" />
                </Cell>
                <Cell>
                  <StatePill dispute={dispute} />
                </Cell>
                <Cell>{reasonTitle(dispute.reason)}</Cell>
                <Cell>
                  <Id value={dispute.sessionId} page="session" />
                </Cell>
                <Cell>
                  <Id value={dispute.renterId} page="user" />
                </Cell>
                <Cell>
                  <RelativeTime value={dispute.createdAt} />
                </Cell>
                <Cell>
                  {dispute.refundPaise == null ? (
                    "—"
                  ) : (
                    <Money paise={dispute.refundPaise} currency={dispute.currency} />
                  )}
                </Cell>
                <Cell>
                  <RowLink href={`/admin/disputes/?id=${dispute.id}`}>
                    Open<span className="sr-only"> report {dispute.id}</span>
                  </RowLink>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
    </AdminPage>
  );
}

function DisputeRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const can = useCan();
  const dispute = useQuery(RECORDS.dispute(id));
  const [action, setAction] = useState<"refund" | "none" | null>(null);
  const [rupees, setRupees] = useState("");
  const [flagHost, setFlagHost] = useState(false);
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN] });
  return (
    <AdminPage
      title="Report"
      name={`…${id.slice(-8)}`}
      trail={[{ label: "Reports", href: "/admin/disputes/" }]}
    >
      <QueryView query={dispute} what="this report">
        {(found) => (
          <>
            <Summary found={found} />
            {found.dispute.state === "open" && (
              <div className="flex flex-wrap gap-2">
                <ActionButton
                  data-testid="refund"
                  permission="disputes.refund"
                  variant="primary"
                  onClick={() => setAction("refund")}
                >
                  Refund
                </ActionButton>
                <ActionButton
                  data-testid="no-refund"
                  permission="disputes.decide"
                  variant="secondary"
                  onClick={() => setAction("none")}
                >
                  No refund
                </ActionButton>
              </div>
            )}
            <ActionSheet
              open={action === "refund"}
              onOpenChange={(next) => !next && setAction(null)}
              record={found.dispute}
              typed={found.dispute.id.slice(0, 8)}
              title="Refund this report?"
              change={
                <>
                  The amount goes to the renter&apos;s credit. It comes out of the platform&apos;s commission
                  first ({formatMoney(found.session.commissionPaise, found.session.currency)} kept on this
                  session), then the host&apos;s share: at most{" "}
                  {formatMoney(found.session.paidPaise, found.session.currency)}, what the session cost less
                  anything given back. The renter reads your reason.
                </>
              }
              confirm="Refund"
              extra={
                <>
                  <SmallField
                    name="amount"
                    label={`Amount in ${currencySign(found.session.currency)}`}
                    value={rupees}
                    onChange={setRupees}
                    inputMode="decimal"
                  />
                  <FlagHost found={found} checked={flagHost} onChange={setFlagHost} />
                </>
              }
              onConfirm={async (reason) => {
                const paise = parseMoney(rupees, found.session.currency);
                const problem = refundProblem(paise, found.session.paidPaise, found.session.currency);
                if (problem !== null || paise === null) {
                  throw new SheetProblem(problem ?? "Give an amount.");
                }
                await adminData(
                  adminApi.POST("/admin/v1/disputes/{id}/refund", {
                    params: { path: { id } },
                    body: { amountPaise: paise, reason, flagHost },
                  }),
                );
                await refresh();
              }}
            />
            <ActionSheet
              open={action === "none"}
              onOpenChange={(next) => !next && setAction(null)}
              record={found.dispute}
              title="Close this report without a refund?"
              change="No money moves. The renter reads your reason, so say what you found. The hold on the host's payout for this session ends."
              confirm="Close without a refund"
              extra={<FlagHost found={found} checked={flagHost} onChange={setFlagHost} />}
              onConfirm={async (reason) => {
                await adminData(
                  adminApi.POST("/admin/v1/disputes/{id}/no-refund", {
                    params: { path: { id } },
                    body: { reason, flagHost },
                  }),
                );
                await refresh();
              }}
            />
            {can("sessions.read") && <Evidence found={found} />}
            <SessionLog sessionId={found.dispute.sessionId} purpose="judging this report" />
            <HostRecord found={found} />
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}

/** The report itself, what was decided, and how the session ended and what it cost. */
function Summary({ found }: { found: AdminDispute }) {
  const { dispute, session, rating } = found;
  return (
    <>
      <KeyValueList
        items={[
          ["State", <StatePill key="state" dispute={dispute} />],
          ["Reason", reasonTitle(dispute.reason)],
          ["Details", dispute.details ?? "—"],
          [
            "Sent",
            <span key="sent" className="tabular">
              <Moment value={dispute.createdAt} />
            </span>,
          ],
          ["Renter", <Id key="renter" value={dispute.renterId} page="user" />],
          ["Session", <Id key="session" value={dispute.sessionId} page="session" />],
          ["Session ended as", word(session.state)],
          [
            "Ran",
            session.startedAt ? (
              <span key="ran" className="tabular">
                <Moment value={session.startedAt} /> to {formatDateTime(session.endedAt)}
              </span>
            ) : (
              "never ran"
            ),
          ],
          [
            "Rating",
            rating ? (
              <span key="rating">
                {rating.stars} of 5{rating.comment ? `: “${rating.comment}”` : ""}
              </span>
            ) : (
              "not rated"
            ),
          ],
        ]}
      />
      <Section title="What it cost">
        <KeyValueList
          items={[
            [
              "The renter paid",
              <span key="paid" data-figure="paid">
                <Money paise={session.paidPaise} currency={session.currency} />
              </span>,
            ],
            [
              "The platform kept",
              <span key="commission" data-figure="commission">
                <Money paise={session.commissionPaise} currency={session.currency} />
              </span>,
            ],
            ...session.hosts.map((host): [string, ReactNode] => [
              "A host kept",
              <span key={host.hostId}>
                <Money paise={host.paise} currency={host.currency} />{" "}
                <Link
                  href={`/admin/hosts/?id=${host.hostId}`}
                  className="tabular underline-offset-4 hover:underline"
                >
                  {host.hostId}
                </Link>
              </span>,
            ]),
          ]}
        />
        <p className="text-caption text-ink-subtle">
          Read now from the ledger, after anything already given back.
        </p>
      </Section>
      {dispute.state !== "open" && (
        <Section title="How it was decided" testId="decided">
          <KeyValueList items={decision(dispute)} />
        </Section>
      )}
    </>
  );
}

function decision(dispute: AdminDisputeSummary): [string, ReactNode][] {
  const items: [string, ReactNode][] = [
    ["Decision", stateWords(dispute)],
    ["Reason the renter reads", dispute.resolutionReason ?? "—"],
    ["Decided by", dispute.resolvedBy ?? "—"],
    [
      "Decided",
      <span key="at" className="tabular">
        {dispute.resolvedAt ? <Moment value={dispute.resolvedAt} /> : "—"}
      </span>,
    ],
  ];
  if (dispute.refundPaise != null) {
    items.push(
      ["Refunded", <Money key="refund" paise={dispute.refundPaise} currency={dispute.currency} />],
      [
        "From the commission",
        <span key="from-commission" data-figure="from-commission">
          <Money paise={dispute.commissionRefundPaise ?? 0} currency={dispute.currency} />
        </span>,
      ],
      [
        "From the hosts",
        <span key="from-hosts" data-figure="from-hosts">
          <Money paise={dispute.hostRefundPaise ?? 0} currency={dispute.currency} />
        </span>,
      ],
    );
  }
  return items;
}

/** The session's timeline, and its minutes as both witnesses saw them, with its settlements and waivers. */
function Evidence({ found }: { found: AdminDispute }) {
  const sessionId = found.dispute.sessionId;
  const session = useQuery({
    queryKey: [ADMIN, "session-record", sessionId],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/sessions/{id}", { params: { path: { id: sessionId } } })),
  });
  const usage = useQuery({
    queryKey: [ADMIN, "session-usage", sessionId],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/sessions/{id}/usage", { params: { path: { id: sessionId } } })),
    // A session that never ran has no usage: the server says it isn't there, which is the answer.
    retry: false,
  });
  return (
    <>
      <Section title="Timeline" testId="timeline">
        <QueryView query={session} what="the session's timeline" skeleton={<TimelineSkeleton />}>
          {(record) => <Timeline events={record.timeline} />}
        </QueryView>
      </Section>
      <Section title="Minutes and charges" testId="minutes">
        {usage.isError && !usage.isFetching && found.session.startedAt == null ? (
          <Empty title="No minutes were metered">It never ran, so nothing was charged for it.</Empty>
        ) : (
          <QueryView query={usage} what="its minutes">
            {(metered) => <Minutes usage={metered} />}
          </QueryView>
        )}
      </Section>
    </>
  );
}

function TimelineSkeleton() {
  return (
    <div role="status" aria-label="Loading the session's timeline" className="flex flex-col gap-2">
      {[0, 1, 2, 3].map((key) => (
        <div key={key} aria-hidden="true" className="skeleton h-5 w-2/3 rounded-control" />
      ))}
    </div>
  );
}

function Minutes({ usage }: { usage: AdminUsage }) {
  const summary = witnessSummary(usage.minutes);
  return (
    <>
      <p className="text-small">
        <span className="tabular">{summary.total}</span> minutes: the agent reported{" "}
        <span className="tabular">{summary.agent}</span>, the lease covered{" "}
        <span className="tabular">{summary.lease}</span>, both saw{" "}
        <span className="tabular">{summary.both}</span>, <span className="tabular">{summary.charged}</span>{" "}
        were charged and <span className="tabular">{summary.waived}</span> waived.
      </p>
      {summary.unusual.length > 0 && (
        <Table
          caption="Minutes that weren't charged in the usual way"
          name="unusual-minutes"
          columns={["Minute", "Agent", "Lease", "Charged", "Waived"]}
        >
          {summary.unusual.map((minute) => (
            <Row key={`${minute.minuteIndex}-${minute.minuteAt}`}>
              <Cell className="tabular">
                <span title={exactly(minute.minuteAt)}>{minute.minuteIndex}</span>
              </Cell>
              <Cell>
                {minute.agentReported ? `reported, attempt ${minute.agentAttempt}` : "didn't report"}
              </Cell>
              <Cell>{minute.leaseAlive ? `covered, attempt ${minute.leaseAttempt}` : "not covered"}</Cell>
              <Cell>{minute.billed ? "yes" : "no"}</Cell>
              <Cell>{minute.waived ? (minute.refundTxn ? "waived and refunded" : "waived") : "no"}</Cell>
            </Row>
          ))}
        </Table>
      )}
      {usage.settlements.length > 0 && (
        <Table
          caption="Settlements"
          name="report-settlements"
          columns={["Window", "Minutes", "Charged", "Host's share", "Commission", "Settled"]}
        >
          {usage.settlements.map((settlement) => (
            <Row key={settlement.txnId}>
              <Cell className="tabular">{settlement.windowNumber}</Cell>
              <Cell className="tabular">{settlement.minutes}</Cell>
              <Cell>
                <Money paise={settlement.amountPaise} currency={usage.currency} />
              </Cell>
              <Cell>
                <Money paise={settlement.hostSharePaise} currency={usage.currency} />
              </Cell>
              <Cell>
                <Money paise={settlement.commissionPaise} currency={usage.currency} />
              </Cell>
              <Cell>
                <RelativeTime value={settlement.settledAt} />
              </Cell>
            </Row>
          ))}
        </Table>
      )}
      {usage.waivers.length > 0 && (
        <Table
          caption="Waivers for a lost host"
          name="lost-host-waivers"
          columns={["Attempt", "Waived from", "Refunded minutes", "Refunded"]}
        >
          {usage.waivers.map((waiver) => (
            <Row key={waiver.attempt}>
              <Cell className="tabular">{waiver.attempt}</Cell>
              <Cell>
                <RelativeTime value={waiver.waivedFrom} />
              </Cell>
              <Cell className="tabular">{waiver.refundedMinutes}</Cell>
              <Cell>
                <Money paise={waiver.refundedPaise} currency={usage.currency} />
              </Cell>
            </Row>
          ))}
        </Table>
      )}
    </>
  );
}

/** Whether resolving the report also marks the host's record (ADR 0039); only a session that ran had a host. */
function FlagHost({
  found,
  checked,
  onChange,
}: {
  found: AdminDispute;
  checked: boolean;
  onChange: (checked: boolean) => void;
}) {
  if (found.session.hostId == null) {
    return null;
  }
  return (
    <label className="flex min-h-touch items-center gap-2 text-small">
      <input
        type="checkbox"
        name="flag-host"
        className="size-5"
        checked={checked}
        onChange={(event) => onChange(event.target.checked)}
      />
      Flag the host&apos;s record: the host was at fault. Admins see it, and the host score uses it; the host
      doesn&apos;t.
    </label>
  );
}

/** The session's host: its record, and every flag on it from earlier reports, the newest first. */
function HostRecord({ found }: { found: AdminDispute }) {
  const hostId = found.session.hostId;
  if (hostId == null) {
    return null;
  }
  return (
    <Section title="The host's record" testId="host-record">
      <p className="text-small">
        <Link href={`/admin/hosts/?id=${hostId}`} className="tabular underline-offset-4 hover:underline">
          {hostId}
        </Link>{" "}
        has {found.hostFlags.length === 0 ? "no flags" : `${found.hostFlags.length} flag(s)`} from reports.
      </p>
      {found.hostFlags.length > 0 && (
        <Table
          caption="Flags on the host's record"
          name="host-flags"
          columns={["Flagged", "By", "Why", "Report"]}
        >
          {found.hostFlags.map((flag) => (
            <Row key={flag.id}>
              <Cell>
                <RelativeTime value={flag.createdAt} />
              </Cell>
              <Cell>{flag.flaggedBy}</Cell>
              <Cell>{flag.reason}</Cell>
              <Cell>
                <RowLink href={`/admin/disputes/?id=${flag.disputeId}`}>
                  Open<span className="sr-only"> report {flag.disputeId}</span>
                </RowLink>
              </Cell>
            </Row>
          ))}
        </Table>
      )}
    </Section>
  );
}
