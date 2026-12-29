import { queryOptions, useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { useState, type ReactNode } from "react";
import { useSearch } from "wouter";
import { StatusChip } from "@/components/ui/StatusChip";
import { Moment, RelativeTime } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { formatDateTime } from "@/lib/time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type Schemas } from "./api";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";
import { ActionButton, useCan } from "./permissions";
import { ListAndRecord } from "./Split";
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
  SmallSelect,
  Table,
  countOf,
  Facts,
} from "./ui";
import { word } from "./words";

type Report = Schemas["AdminMessageReport"];
type ReportRow = Schemas["AdminMessageReportRow"];
type Party = Schemas["AdminMessagesParty"];
type Thread = Schemas["AdminMessageThread"];
type Line = Schemas["AdminThreadMessage"];

const FRESH_MS = 5_000;

const reportQuery = (id: string) =>
  queryOptions({
    queryKey: [ADMIN, "message-report", id],
    queryFn: () => adminData(adminApi.GET("/admin/v1/message-reports/{id}", { params: { path: { id } } })),
    staleTime: FRESH_MS,
  });

/**
 * Message reports (ADR 0078): what renters and hosts reported in their conversations, open ones first and the oldest
 * first, each due within a day. A report shows who reported whom and why; the conversation itself only once the admin
 * gives a reason, which goes in both people's access log. From there: hide a message, warn the reported person, stop
 * them sending for a while, or close the report. A suspension goes through the person's own page and its ladder.
 */
export function MessageReports() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Message report"
      list={<ReportQueue />}
      record={(open) => <ReportRecord id={open} />}
    />
  );
}

function StatePill({ report }: { report: Pick<ReportRow, "state" | "outcome"> }) {
  return (
    <StatusChip
      domain="report"
      state={report.state}
      label={report.state === "open" ? "Open" : report.outcome ? word(report.outcome) : "Resolved"}
    />
  );
}

function ReportQueue() {
  const [state, setState] = useListParam("state", "all");
  const { sort } = useListView();
  const reports = useInfiniteQuery({
    queryKey: [ADMIN, "message-reports", state, sort],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/message-reports", {
          params: {
            query: {
              ...(state === "all" ? {} : { state }),
              ...(sort ? { sort } : {}),
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Message reports" count={countOf(reports, (page) => page.reports)}>
      <div className="list-head">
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
        <ListBar list="message-reports" extra={state === "all" ? {} : { state }} />
      </div>
      <PagedView
        query={reports}
        what="the message reports"
        items={(page) => page.reports}
        empty={
          <Empty title={state === "resolved" ? "Nothing resolved yet" : "No message reports to answer"}>
            Oldest first. Answer each within a day.
          </Empty>
        }
      >
        {(rows) => (
          <Table
            caption="Message reports"
            list="message-reports"
            sorts={{ Sent: "createdAt" }}
            columns={["Report", "State", "Reason", "From", "About", "Sent", ""]}
          >
            {rows.map((report) => (
              <Row key={report.id}>
                <Cell>
                  <Id value={report.id} />
                </Cell>
                <Cell>
                  <StatePill report={report} />
                </Cell>
                <Cell>{word(report.reason)}</Cell>
                <Cell>{report.reporter === "renter" ? "The renter" : "The host"}</Cell>
                <Cell>
                  <Id value={report.reported} page="user" />
                </Cell>
                <Cell>
                  <RelativeTime value={report.createdAt} />
                </Cell>
                <Cell>
                  <RowLink href={`/admin/message-reports/?id=${report.id}`}>
                    Open<span className="sr-only"> message report {report.id}</span>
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

type Action = "read" | "warn" | "restrict" | "resolve" | "lift" | null;

function ReportRecord({ id }: { id: string }) {
  const can = useCan();
  const report = useQuery(reportQuery(id));
  const [action, setAction] = useState<Action>(null);
  const [thread, setThread] = useState<Thread | null>(null);
  const [hiding, setHiding] = useState<Line | null>(null);
  const [days, setDays] = useState("7");
  const [outcome, setOutcome] = useState("no_action");
  const closeWith = (next: boolean) => !next && setAction(null);
  return (
    <AdminPage
      title="Message report"
      name={`…${id.slice(-8)}`}
      trail={[{ label: "Message reports", href: "/admin/message-reports/" }]}
    >
      <QueryView query={report} what="this report">
        {(found) => {
          const reported = found.reporter === "renter" ? found.host : found.renter;
          const open = found.state === "open";
          return (
            <>
              <Summary found={found} />
              {open && (
                <div className="flex flex-wrap gap-2">
                  <ActionButton
                    data-testid="warn"
                    permission="messages.moderate"
                    variant="primary"
                    onClick={() => setAction("warn")}
                  >
                    Warn
                  </ActionButton>
                  <ActionButton
                    data-testid="stop-sending"
                    permission="messages.moderate"
                    variant="secondary"
                    onClick={() => setAction("restrict")}
                  >
                    Stop them sending
                  </ActionButton>
                  <ActionButton
                    data-testid="close-report"
                    permission="messages.moderate"
                    variant="secondary"
                    onClick={() => setAction("resolve")}
                  >
                    Close the report
                  </ActionButton>
                </div>
              )}
              <ActionSheet
                open={action === "warn"}
                onOpenChange={closeWith}
                record={found}
                title="Warn them about their messages?"
                change="They get a warning on their account, by email and in the app, and the report closes as warned. Nothing else changes."
                confirm="Warn"
                onConfirm={(reason) =>
                  adminData(
                    adminApi.POST("/admin/v1/message-reports/{id}/warn", {
                      params: { path: { id } },
                      body: { reason },
                    }),
                  )
                }
              />
              <ActionSheet
                open={action === "restrict"}
                onOpenChange={closeWith}
                record={found}
                title="Stop them sending messages?"
                change="They can't send in any conversation until the time is up; they can still read. A later restriction replaces this one. The report closes as restricted."
                confirm="Stop them sending"
                destructive
                extra={
                  <SmallSelect
                    label="For"
                    value={days}
                    onChange={setDays}
                    options={[
                      ["1", "1 day"],
                      ["7", "7 days"],
                      ["30", "30 days"],
                      ["90", "90 days"],
                    ]}
                  />
                }
                onConfirm={(reason) =>
                  adminData(
                    adminApi.POST("/admin/v1/message-reports/{id}/restrict", {
                      params: { path: { id } },
                      body: { days: Number(days), reason },
                    }),
                  )
                }
              />
              <ActionSheet
                open={action === "resolve"}
                onOpenChange={closeWith}
                record={found}
                title="Close this report?"
                change="Nobody is told. Say what you found, for the next admin who reads it."
                confirm="Close the report"
                extra={
                  <SmallSelect
                    label="Outcome"
                    value={outcome}
                    onChange={setOutcome}
                    options={[
                      ["no_action", word("no_action")],
                      ["hidden", "A message was hidden"],
                      ["suspended", "Suspended from their page"],
                    ]}
                  />
                }
                onConfirm={(reason) =>
                  adminData(
                    adminApi.POST("/admin/v1/message-reports/{id}/resolve", {
                      params: { path: { id } },
                      body: { outcome, reason },
                    }),
                  )
                }
              />
              {reported.restrictedUntil != null && reported.restrictionVersion != null && (
                <ActionSheet
                  open={action === "lift"}
                  onOpenChange={closeWith}
                  record={{ version: reported.restrictionVersion }}
                  title="Let them send again?"
                  change={`Their restriction ends now instead of ${formatDateTime(reported.restrictedUntil)}.`}
                  confirm="Let them send"
                  onConfirm={(reason) =>
                    adminData(
                      adminApi.POST("/admin/v1/message-restrictions/{userId}/lift", {
                        params: { path: { userId: reported.id } },
                        body: { reason },
                      }),
                    )
                  }
                />
              )}
              <Section title="The two people">
                <Facts
                  items={[
                    ["Renter", <PartyName key="renter" party={found.renter} />],
                    ["Host", <PartyName key="host" party={found.host} />],
                    [
                      "Restricted",
                      reported.restrictedUntil == null ? (
                        "no"
                      ) : (
                        <span key="until" className="flex flex-wrap items-center gap-2">
                          <span className="tabular">until {formatDateTime(reported.restrictedUntil)}</span>
                          {reported.restrictionVersion != null && (
                            <ActionButton
                              data-testid="lift"
                              permission="messages.moderate"
                              variant="secondary"
                              onClick={() => setAction("lift")}
                            >
                              Lift
                            </ActionButton>
                          )}
                        </span>
                      ),
                    ],
                  ]}
                />
                <p className="text-caption text-ink-subtle">
                  A suspension goes through the person&apos;s own page, on the enforcement ladder.
                </p>
              </Section>
              {can("messages.read") && (
                <Section
                  title="The conversation"
                  action={
                    thread === null ? (
                      <ActionButton
                        data-testid="read-thread"
                        permission="messages.read"
                        variant="secondary"
                        onClick={() => setAction("read")}
                      >
                        Read the conversation
                      </ActionButton>
                    ) : undefined
                  }
                >
                  {thread === null ? (
                    <p className="text-small text-ink-subtle">
                      Read only with a reason: it goes in both people&apos;s access log with your name.
                    </p>
                  ) : (
                    <ThreadLines
                      thread={thread}
                      found={found}
                      onHide={open && can("messages.moderate") ? setHiding : undefined}
                    />
                  )}
                </Section>
              )}
              <ActionSheet
                open={action === "read"}
                onOpenChange={closeWith}
                title="Read this conversation?"
                change="Both people's access logs record that you read it, with your reason. They can see it in their data export."
                confirm="Read it"
                onConfirm={async (reason) => {
                  setThread(
                    await adminData(
                      adminApi.POST("/admin/v1/message-reports/{id}/thread", {
                        params: { path: { id } },
                        body: { reason },
                      }),
                    ),
                  );
                }}
              />
              {hiding !== null && (
                <ActionSheet
                  open
                  onOpenChange={(next) => !next && setHiding(null)}
                  record={hiding}
                  title="Hide this message?"
                  change="Neither person sees its words again; the conversation shows that a message was hidden. It stays here for admins."
                  confirm="Hide"
                  destructive
                  onConfirm={async (reason) => {
                    await adminData(
                      adminApi.POST("/admin/v1/message-reports/{id}/messages/{messageId}/hide", {
                        params: { path: { id, messageId: hiding.id } },
                        body: { reason },
                      }),
                    );
                    const now = new Date().toISOString();
                    setThread((shown) =>
                      shown === null
                        ? shown
                        : {
                            ...shown,
                            messages: shown.messages.map((line) =>
                              line.id === hiding.id
                                ? { ...line, hiddenAt: now, version: line.version + 1 }
                                : line,
                            ),
                          },
                    );
                  }}
                />
              )}
            </>
          );
        }}
      </QueryView>
    </AdminPage>
  );
}

function PartyName({ party }: { party: Party }) {
  return (
    <span className="inline-flex flex-wrap items-center gap-2">
      <span>
        {party.deleted ? "Deleted account" : party.username ? `@${party.username}` : "No username yet"}
      </span>
      <Id value={party.id} page="user" />
    </span>
  );
}

/** Who reported whom, why, and how it ended. */
function Summary({ found }: { found: Report }) {
  const items: [string, ReactNode][] = [
    ["State", <StatePill key="state" report={found} />],
    ["Reason", word(found.reason)],
    [
      "Details",
      found.details == null ? (
        "—"
      ) : (
        <span key="details" translate="no">
          {found.details}
        </span>
      ),
    ],
    ["From", found.reporter === "renter" ? "The renter" : "The host"],
    [
      "Sent",
      <span key="sent" className="tabular">
        <Moment value={found.createdAt} />
      </span>,
    ],
  ];
  if (found.resolvedAt != null) {
    items.push([
      "Resolved",
      <span key="resolved" className="tabular">
        <Moment value={found.resolvedAt} />
      </span>,
    ]);
  }
  return <Facts items={items} />;
}

/**
 * The conversation as it was written (ADR 0082): hidden, edited and deleted messages marked, with the words they held
 * before, the message each reply quotes, and the reactions. The reported one stands out.
 */
function ThreadLines({
  thread,
  found,
  onHide,
}: {
  thread: Thread;
  found: Report;
  onHide: ((line: Line) => void) | undefined;
}) {
  if (thread.messages.length === 0) {
    return <p className="text-small text-ink-subtle">No messages in this conversation.</p>;
  }
  const name = (sender: string) =>
    sender === "renter"
      ? found.renter.username
        ? `@${found.renter.username}`
        : "Renter"
      : found.host.username
        ? `@${found.host.username}`
        : "Host";
  const words = (line: Line) => {
    if (line.deletedAt != null) {
      return "Deleted by its writer for both.";
    }
    if (line.kind === "erased") {
      return "A message from an account since deleted.";
    }
    return line.kind === "renamed" ? `Changed their username: ${line.body}` : line.body;
  };
  return (
    <ol className="flex flex-col gap-2">
      {thread.messages.map((line) => (
        <li
          key={line.id}
          className={cn(
            "flex flex-col gap-1 rounded-card border border-hairline px-4 py-2",
            line.reported ? "bg-surface-3" : "bg-surface-1",
          )}
        >
          <div className="flex flex-wrap items-center gap-2 text-caption text-ink-subtle">
            <span className="font-medium text-ink">{name(line.sender)}</span>
            <span className="tabular">{formatDateTime(line.createdAt)}</span>
            {line.reported && <StatusChip size="sm" domain="report" state="open" label="Reported" />}
            {line.hiddenAt != null && <span>Hidden {formatDateTime(line.hiddenAt)}</span>}
            {line.editedAt != null && <span>Edited {formatDateTime(line.editedAt)}</span>}
            {line.deletedAt != null && <span>Deleted {formatDateTime(line.deletedAt)}</span>}
            {onHide && line.kind === "text" && line.hiddenAt == null && (
              <ActionButton
                data-testid="hide-message"
                permission="messages.moderate"
                variant="secondary"
                onClick={() => onHide(line)}
              >
                Hide
              </ActionButton>
            )}
          </div>
          {line.replyTo != null && (
            <Kept
              label="In reply to"
              body={thread.messages.find((one) => one.id === line.replyTo)}
              words={words}
            />
          )}
          <p
            translate={line.kind === "text" ? "no" : undefined}
            className={cn(
              "text-small break-words whitespace-pre-wrap",
              line.hiddenAt != null && "text-ink-subtle",
            )}
          >
            {words(line)}
          </p>
          {line.versions.map((version) => (
            <div key={version.replacedAt} className="flex flex-col border-s-2 border-hairline-strong ps-2">
              <span className="text-caption text-ink-subtle">
                {version.why === "deleted" ? "Its words when deleted" : "Before the edit of"}{" "}
                {formatDateTime(version.replacedAt)}
              </span>
              <p translate="no" className="text-small break-words whitespace-pre-wrap">
                {version.body}
              </p>
            </div>
          ))}
          {line.reactions.length > 0 && (
            <p className="flex flex-wrap gap-2 text-caption text-ink-subtle">
              {line.reactions.map((reaction) => (
                <span key={reaction.side}>
                  <span translate="no">{reaction.emoji}</span> {name(reaction.side)}
                </span>
              ))}
            </p>
          )}
        </li>
      ))}
    </ol>
  );
}

/** The message a reply quotes, as the conversation holds it now. */
function Kept({
  label,
  body,
  words,
}: {
  label: string;
  body: Line | undefined;
  words: (line: Line) => string;
}) {
  return (
    <p className="truncate text-caption text-ink-subtle">
      {label}: {body ? <span translate="no">{words(body)}</span> : "a message no longer here"}
    </p>
  );
}
