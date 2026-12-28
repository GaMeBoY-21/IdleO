import { dayEnd, hourHere, midnight } from "@/lib/time";
import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { useMemo, useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { Link, useSearch } from "wouter";
import { Money } from "@/components/ui/Money";
import { Moment, RelativeTime } from "@/components/ui/Time";
import type { components } from "@/api/schema.gen";
import { formatBytes } from "@/lib/bytes";
import { formatMoney } from "@/lib/money";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { RECORDS } from "./recordQueries";
import { word } from "./words";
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
  Facts,
} from "./ui";
import { ListAndRecord } from "./Split";
import { usePaletteActions } from "./Palette";
import { SessionTabs } from "./Records";
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { useListParams, useListView, useDraft } from "./listView";

/** Sessions (ADR 0027): find them; one opens with its timeline and attempts, and can be stopped while it runs. */
export function Sessions() {
  const search = new URLSearchParams(useSearch());
  const id = search.get("id");
  return (
    <ListAndRecord
      id={id}
      label="Session"
      list={<SessionSearch user={search.get("user") ?? ""} host={search.get("host") ?? ""} />}
      record={(open) => <SessionRecord id={open} />}
    />
  );
}

const STATES = [
  "REQUESTED",
  "MATCHED",
  "PROVISIONING",
  "RUNNING",
  "HOST_LOST",
  "FINISHING",
  "COMPLETED",
  "FAILED",
  "CANCELLED",
  "NO_HOST_FREE",
  "ENDED_REFUNDED",
];

function SessionSearch({ user, host }: { user: string; host: string }) {
  const [asked, setAsked] = useListParams({
    session: "",
    user,
    host,
    state: "",
    from: "",
    to: "",
    // From a cell of the control room's demand heatmap.
    demandClass: "",
    demandHour: "",
    served: "",
    since: "",
  });
  const [form, setForm] = useDraft(asked);
  const view = useListView();
  const set = (field: keyof typeof form) => (value: string) => setForm({ ...form, [field]: value });
  const sessions = useInfiniteQuery({
    queryKey: [ADMIN, "sessions", asked, view],
    queryFn: ({ pageParam }) => {
      const from = asked.since || (midnight(asked.from) ?? "");
      const to = dayEnd(asked.to) ?? "";
      return adminData(
        adminApi.GET("/admin/v1/sessions", {
          params: {
            query: {
              ...(asked.session ? { id: asked.session } : {}),
              ...(asked.user ? { user: asked.user } : {}),
              ...(asked.host ? { host: asked.host } : {}),
              ...(asked.state ? { state: asked.state } : {}),
              ...(from ? { from } : {}),
              ...(to ? { to } : {}),
              ...(asked.demandClass ? { demandClass: Number(asked.demandClass) } : {}),
              ...(asked.demandHour ? { demandHour: Number(asked.demandHour) } : {}),
              ...(asked.served ? { served: asked.served === "true" } : {}),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      );
    },
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Sessions" count={countOf(sessions, (page) => page.sessions)}>
      <FilterBar
        onSubmit={() =>
          setAsked({ ...form, session: form.session.trim(), user: form.user.trim(), host: form.host.trim() })
        }
      >
        <SmallField
          label="Session id"
          name="session"
          takes="id"
          value={form.session}
          onChange={set("session")}
        />
        <SmallField label="Renter id" takes="id" value={form.user} onChange={set("user")} />
        <SmallField label="Host id" takes="id" value={form.host} onChange={set("host")} />
        <SmallSelect
          label="State"
          value={form.state}
          onChange={set("state")}
          options={[["", "Any"], ...STATES.map((state): [string, string] => [state, word(state)])]}
        />
        <SmallField label="Booked from" type="date" value={form.from} onChange={set("from")} width="w-40" />
        <SmallField label="Booked before" type="date" value={form.to} onChange={set("to")} width="w-40" />
      </FilterBar>
      {asked.demandClass && (
        <p role="status" className="flex flex-wrap items-center gap-2 text-small">
          Bookings for a {Math.round(Number(asked.demandClass) / 1_000)} GB GPU asked from{" "}
          {hourHere(Number(asked.demandHour)).label}, over the last 7 days.
          <Link
            href="/admin/sessions/"
            className="inline-flex min-h-touch items-center underline underline-offset-4 md:min-h-9"
          >
            Show every session
          </Link>
        </p>
      )}
      <ListBar
        list="sessions"
        filters={{ session: "id", user: "user", host: "host" }}
        extra={{
          ...(asked.state ? { state: asked.state.toUpperCase() } : {}),
          ...(asked.since || (midnight(asked.from) ?? "")
            ? { from: asked.since || (midnight(asked.from) ?? "") }
            : {}),
          ...(dayEnd(asked.to) ? { to: dayEnd(asked.to)! } : {}),
          ...(asked.demandClass ? { demandClass: asked.demandClass } : {}),
          ...(asked.demandHour ? { demandHour: asked.demandHour } : {}),
          ...(asked.served ? { served: asked.served } : {}),
        }}
      />
      <PagedView
        query={sessions}
        what="sessions"
        items={(page) => page.sessions}
        empty={<Empty title="No sessions match" />}
      >
        {(rows) => (
          <Table
            caption="Sessions"
            list="sessions"
            sorts={{ State: "state", Booked: "createdAt" }}
            columns={["Session", "State", "Template", "Renter", "Host", "Price", "Booked", ""]}
          >
            {rows.map((session) => (
              <Row key={session.id}>
                <Cell>
                  <Id value={session.id} page="session" />
                </Cell>
                <Cell>
                  <SessionState state={session.state} />
                </Cell>
                <Cell>{session.templateId}</Cell>
                <Cell>
                  <Id value={session.renterId} page="user" />
                </Cell>
                <Cell>{session.hostId ? <Id value={session.hostId} page="host" /> : "—"}</Cell>
                <Cell className="tabular">
                  {session.pricePerHour == null
                    ? "—"
                    : `${formatMoney(session.pricePerHour, session.currency)}/hour`}
                </Cell>
                <Cell>
                  <RelativeTime value={session.createdAt} />
                </Cell>
                <Cell>
                  <RowLink href={`/admin/sessions/?id=${session.id}`}>
                    Open<span className="sr-only"> session {session.id}</span>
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

function SessionState({ state }: { state: string }) {
  return <StatusChip size="sm" domain="session" state={state} exact />;
}

function SessionRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const session = useQuery({
    ...RECORDS.session(id),
    refetchInterval: (query) => (query.state.data?.settled ? false : 5_000),
  });
  const [stopping, setStopping] = useState(false);
  const running = session.data?.session.state === "RUNNING";
  usePaletteActions(
    useMemo(
      () =>
        running
          ? [{ label: "Force stop this session…", permission: "sessions.stop", run: () => setStopping(true) }]
          : [],
      [running],
    ),
  );
  return (
    <AdminPage
      title="Session"
      name={`…${id.slice(-8)}`}
      trail={[{ label: "Sessions", href: "/admin/sessions/" }]}
    >
      <QueryView query={session} what="this session">
        {(found) => {
          const summary = found.session;
          return (
            <>
              <Facts
                items={[
                  [
                    "Session id",
                    <span key="id" className="tabular">
                      {summary.id}
                    </span>,
                  ],
                  ["State", <SessionState key="state" state={summary.state} />],
                  ["Template", summary.templateId],
                  ["Renter", <Id key="renter" value={summary.renterId} page="user" />],
                  ["Host", summary.hostId ? <Id key="host" value={summary.hostId} page="host" /> : "—"],
                  [
                    "Price",
                    summary.pricePerHour == null
                      ? `at most ${formatMoney(summary.maxPricePerHour, summary.currency)}/hour`
                      : `${formatMoney(summary.pricePerHour, summary.currency)}/hour`,
                  ],
                  ["Ended for", summary.errorCode ?? "—"],
                ]}
              />
              {(summary.state === "RUNNING" || summary.state === "FINISHING") && (
                <ActionButton
                  permission="sessions.stop"
                  variant="secondary"
                  className="self-start"
                  onClick={() => setStopping(true)}
                  disabled={summary.state === "FINISHING"}
                  data-testid="force-stop"
                >
                  {summary.state === "FINISHING" ? "Stopping…" : "Force stop"}
                </ActionButton>
              )}
              <ActionSheet
                open={stopping}
                onOpenChange={setStopping}
                record={found.session}
                title="Force-stop this session?"
                change={`Its agent stops it at once, without a checkpoint. It settles like any stopped session: the minutes it ran are charged (${formatMoney(found.chargedPaise + found.accruedPaise, summary.currency)} so far), and the renter is told we stopped it.`}
                confirm="Force stop"
                destructive
                onConfirm={async (reason) => {
                  await adminData(
                    adminApi.POST("/admin/v1/sessions/{id}/stop", {
                      params: { path: { id } },
                      body: { reason },
                    }),
                  );
                  await client.invalidateQueries({ queryKey: [ADMIN] });
                }}
              />
              <Section title="How it went" testId="timeline">
                <Timeline events={found.timeline} />
              </Section>
              {/* Three different things (ADR 0093), never one standing in for another. */}
              <Section title="Permission: when it was allowed to run" testId="permission">
                <p className="text-caption text-ink-subtle">
                  Our server&apos;s own record: the laptop was connected and had leave to run the job. It
                  doesn&apos;t say that the job ran.
                </p>
                {found.attempts.length === 0 ? (
                  <Empty title="It never reached a host" />
                ) : (
                  <Table
                    caption="Attempts"
                    name="attempts"
                    columns={["Attempt", "Host", "Price", "Ran from", "Ended", "Stop asked"]}
                  >
                    {found.attempts.map((attempt) => (
                      <Row key={attempt.attempt}>
                        <Cell className="tabular">{attempt.attempt}</Cell>
                        <Cell>
                          <Id value={attempt.hostId} page="host" />
                        </Cell>
                        <Cell className="tabular">
                          {formatMoney(attempt.pricePerHour, summary.currency)}/hour
                        </Cell>
                        <Cell>
                          {attempt.runningAt ? <RelativeTime value={attempt.runningAt} /> : "never ran"}
                        </Cell>
                        <Cell>{attempt.endedAt ? <RelativeTime value={attempt.endedAt} /> : "—"}</Cell>
                        <Cell>{attempt.stopReason ?? "—"}</Cell>
                      </Row>
                    ))}
                  </Table>
                )}
              </Section>
              <SessionEvidence id={id} settled={found.settled} />
              <Section title="Charge: what it cost" testId="charge">
                <p className="text-caption text-ink-subtle">
                  The minutes both our server and the laptop&apos;s app counted, by the ledger. What&apos;s
                  under Evidence never changes it.
                </p>
                <Facts
                  items={[
                    [
                      "Charged",
                      <span key="charged">
                        <Money paise={found.chargedPaise} currency={summary.currency} />
                        {found.settled
                          ? ""
                          : found.accruedPaise > 0
                            ? `, and ${formatMoney(found.accruedPaise, summary.currency)} not settled yet`
                            : ", so far"}
                      </span>,
                    ],
                    [
                      "Spending cap",
                      <Money key="cap" paise={summary.maxSpendPaise} currency={summary.currency} />,
                    ],
                  ]}
                />
              </Section>
              {/* Under the record once it's in, so it doesn't sit under the loading one and then jump down. */}
              <SessionTabs id={id} />
            </>
          );
        }}
      </QueryView>
    </AdminPage>
  );
}

type Evidence = components["schemas"]["SessionEvidenceView"];
type Received = components["schemas"]["EvidenceReceived"];

/** What storage has of one kind, by its own clock. */
function Arrived({ of }: { of: Received }) {
  if (of.files === 0 || of.first == null || of.last == null) {
    return <>None</>;
  }
  return (
    <>
      <span className="tabular">{of.files}</span>, {formatBytes(of.bytes)}, <Moment value={of.first} /> to{" "}
      <Moment value={of.last} />
    </>
  );
}

const TEST_JOB: Record<NonNullable<Evidence["testJob"]>["state"], string> = {
  booked: "still running",
  passed: "the right answer",
  failed: "failed",
  no_answer: "ended early, which says nothing about the laptop",
};

/**
 * What says the job ran (ADR 0093): what storage received and when, and what the laptop's own app said. It's written down
 * once the session is settled, and never changes the charge.
 */
function SessionEvidence({ id, settled }: { id: string; settled: boolean }) {
  const evidence = useQuery({
    queryKey: [ADMIN, "session-evidence", id],
    queryFn: () => adminData(adminApi.GET("/admin/v1/sessions/{id}/evidence", { params: { path: { id } } })),
    refetchInterval: (query) => (query.state.data?.state === "waiting" ? 15_000 : false),
  });
  return (
    <Section title="Evidence: what says it ran" testId="evidence">
      <p className="text-caption text-ink-subtle">
        What storage received, by storage&apos;s clock, and what the laptop&apos;s app reported. The laptop is
        its host&apos;s, so none of this is proof.
      </p>
      <QueryView query={evidence} what="this session's evidence">
        {(found) => (
          <>
            {found.testJob && (
              <p className="text-small" data-testid="test-job">
                This is one of our own test jobs: {TEST_JOB[found.testJob.state]}
                {found.testJob.seconds == null
                  ? ""
                  : `, in ${found.testJob.seconds} seconds (under ${found.testJob.limitSeconds} is expected)`}
                {found.testJob.detail ? `. ${found.testJob.detail}` : ""}.
              </p>
            )}
            {found.attempts.length === 0 ? (
              <Empty
                title={
                  found.state === "waiting"
                    ? "Being looked at now"
                    : settled
                      ? "None kept"
                      : "Written down once it's settled"
                }
              />
            ) : (
              <Table
                caption="Evidence"
                name="evidence"
                columns={[
                  "Attempt",
                  "Log",
                  "Checkpoints",
                  "Outputs",
                  "Minutes reported",
                  "No GPU use",
                  "GPU %",
                ]}
              >
                {found.attempts.map((attempt) => (
                  <Row key={attempt.attempt}>
                    <Cell className="tabular">{attempt.attempt}</Cell>
                    <Cell>
                      <Arrived of={attempt.logs} />
                    </Cell>
                    <Cell>
                      <Arrived of={attempt.checkpoints} />
                    </Cell>
                    <Cell>
                      <Arrived of={attempt.outputs} />
                    </Cell>
                    <Cell className="tabular">{attempt.reportedMinutes}</Cell>
                    <Cell className="tabular">
                      {attempt.idleMinutes} of {attempt.chargedMinutes} charged
                    </Cell>
                    <Cell className="tabular">{attempt.avgGpuPercent ?? "—"}</Cell>
                  </Row>
                ))}
              </Table>
            )}
          </>
        )}
      </QueryView>
    </Section>
  );
}
