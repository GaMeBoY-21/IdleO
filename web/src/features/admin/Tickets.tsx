import { say } from "virtual:words";
import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { useSearch } from "wouter";
import { TextArea } from "@/components/ui/Inputs";
import { Moment, RelativeTime } from "@/components/ui/Time";
import { problemMessage } from "@/lib/problems";
import { ticketNumber } from "@/lib/support";
import { formatDay } from "@/lib/time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type TicketStatus } from "./api";
import { RECORDS } from "./recordQueries";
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
import { ListAndRecord } from "./Split";
import { ActionButton, useCan } from "./permissions";
import { Reveal } from "./Reveal";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

/** The topics, as the server lists them (Tickets.TOPICS), for the filter. */
const TOPICS: [string, string][] = [
  ["", "Every topic"],
  ["privacy", "Privacy requests"],
  ["grievance", "Grievances"],
  ["session", "Sessions"],
  ["money", "Money and credit"],
  ["hosting", "Hosting"],
  ["account", "Accounts"],
  ["report", "Reports about someone"],
];

const STATUS: Record<string, string> = {
  open: "Open",
  waiting: "Waiting on the person",
  resolved: "Resolved",
};
const STATUSES: TicketStatus[] = ["open", "waiting", "resolved"];
const asStatus = (value: string): TicketStatus => STATUSES.find((status) => status === value) ?? "open";

/**
 * Tickets (ADR 0037): messages to support, open ones first, by due date with the overdue highlighted. One opens with
 * its messages, the person and the session or machine it names; an answer is emailed with its number in the subject,
 * and a privacy request can start the person's export or show where their deletion stands. Every action is audited.
 */
export function Tickets() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Ticket"
      list={<TicketQueue />}
      record={(open) => <TicketRecord id={open} />}
    />
  );
}

function TicketQueue() {
  const [topic, setTopic] = useListParam("topic", "");
  const [status, setStatus] = useListParam("status", "open");
  const [age, setAge] = useListParam("age", "");
  const [now] = useState(() => Date.now());
  const view = useListView();
  const tickets = useInfiniteQuery({
    queryKey: [ADMIN, "tickets", topic, status, age, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/tickets", {
          params: {
            query: {
              ...(topic ? { topic } : {}),
              ...(status ? { status } : {}),
              ...(age ? { olderThanDays: Number(age) } : {}),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Tickets" count={countOf(tickets, (page) => page.tickets)}>
      <div className="list-head">
        <div className="flex flex-wrap items-end gap-4">
          <SmallSelect label="Topic" value={topic} onChange={setTopic} options={TOPICS} />
          <SmallSelect
            label="Status"
            value={status}
            onChange={setStatus}
            options={[
              ["open", "Open"],
              ["waiting", "Waiting on the person"],
              ["resolved", "Resolved"],
              ["", "All"],
            ]}
          />
          <SmallSelect
            label="Age"
            value={age}
            onChange={setAge}
            options={[
              ["", "Any age"],
              ["2", "Older than 2 days"],
              ["7", "Older than a week"],
              ["30", "Older than a month"],
            ]}
          />
        </div>
        <ListBar
          list="tickets"
          filters={{ topic: "topic", status: "status" }}
          extra={age ? { before: new Date(now - Number(age) * 86_400_000).toISOString() } : {}}
        />
      </div>
      <PagedView
        query={tickets}
        what="tickets"
        items={(page) => page.tickets}
        empty={<Empty title="No tickets" />}
      >
        {(rows) => (
          <Table
            caption="Tickets"
            list="tickets"
            sorts={{ Ticket: "number", Due: "due", Arrived: "createdAt" }}
            columns={["Ticket", "Topic", "Status", "Due", "Arrived"]}
          >
            {rows.map((ticket) => (
              <Row key={ticket.id} className={ticket.overdue ? "bg-surface-2" : undefined}>
                <Cell>
                  <RowLink href={`/admin/tickets/?id=${ticket.id}`}>{ticketNumber(ticket.number)}</RowLink>
                </Cell>
                <Cell>{TOPICS.find(([code]) => code === ticket.topic)?.[1] ?? ticket.topic}</Cell>
                <Cell>
                  <StatusChip size="sm" domain="ticket" state={ticket.status} />
                </Cell>
                <Cell>
                  {ticket.dueAt ? (
                    ticket.overdue ? (
                      <StatusChip
                        size="sm"
                        domain="due"
                        state="overdue"
                        label={`Overdue since ${formatDay(ticket.dueAt)}`}
                      />
                    ) : (
                      formatDay(ticket.dueAt)
                    )
                  ) : (
                    "—"
                  )}
                </Cell>
                <Cell>
                  <RelativeTime value={ticket.createdAt} />
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
    </AdminPage>
  );
}

/** A ticket's topic, in words. */
const topicOf = (topic: string) => say(TOPICS.find(([code]) => code === topic)?.[1] ?? topic);

function TicketRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const can = useCan();
  const thread = useQuery(RECORDS.ticket(id));
  const [answer, setAnswer] = useState("");
  const [after, setAfter] = useState<TicketStatus>("waiting");
  const [answerError, setAnswerError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const [changing, setChanging] = useState<TicketStatus | null>(null);
  const [exporting, setExporting] = useState(false);
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN, "ticket", id] });

  return (
    <AdminPage
      title="Ticket"
      name={
        thread.data
          ? `${ticketNumber(thread.data.ticket.number)} · ${topicOf(thread.data.ticket.topic)}`
          : null
      }
      trail={[{ label: "Tickets", href: "/admin/tickets/" }]}
    >
      <QueryView query={thread} what="this ticket">
        {({ ticket, messages }) => (
          <>
            <Facts
              items={[
                ["Status", <StatusChip key="status" size="sm" domain="ticket" state={ticket.status} />],
                [
                  "Answer to",
                  ticket.replyTo ? (
                    <Reveal key="reply" field="reply_to" id={ticket.id} masked={ticket.replyTo} />
                  ) : (
                    "Erased"
                  ),
                ],
                [
                  "Person",
                  ticket.userId ? (
                    <RowLink href={`/admin/users/?id=${ticket.userId}`}>
                      <Id value={ticket.userId} />
                    </RowLink>
                  ) : (
                    "Not signed in"
                  ),
                ],
                [
                  "Session",
                  ticket.sessionId ? (
                    <RowLink href={`/admin/sessions/?id=${ticket.sessionId}`}>
                      <Id value={ticket.sessionId} />
                    </RowLink>
                  ) : (
                    "—"
                  ),
                ],
                [
                  "Laptop",
                  ticket.hostId ? (
                    <RowLink href={`/admin/hosts/?id=${ticket.hostId}`}>
                      <Id value={ticket.hostId} />
                    </RowLink>
                  ) : (
                    "—"
                  ),
                ],
                [
                  "Due",
                  ticket.dueAt ? (
                    ticket.overdue ? (
                      <StatusChip
                        size="sm"
                        domain="due"
                        state="overdue"
                        label={`Overdue since ${formatDay(ticket.dueAt)}`}
                      />
                    ) : (
                      formatDay(ticket.dueAt)
                    )
                  ) : (
                    "No due date"
                  ),
                ],
              ]}
            />
            <div className="flex flex-wrap gap-2">
              {STATUSES.filter((status) => status !== ticket.status).map((status) => (
                <ActionButton
                  data-testid="mark"
                  permission="tickets.reply"
                  key={status}
                  variant="secondary"
                  onClick={() => setChanging(status)}
                >
                  Mark {STATUS[status]?.toLowerCase()}
                </ActionButton>
              ))}
            </div>
            {can("privacy.read") &&
              (ticket.topic === "privacy" || ticket.topic === "grievance") &&
              ticket.userId && <PrivacyRequest userId={ticket.userId} onExport={() => setExporting(true)} />}
            <Section title="Messages">
              <ol className="flex flex-col gap-2">
                {messages.map((message) => (
                  <li
                    key={`${message.createdAt}${message.author}`}
                    data-author={message.author}
                    className={`flex flex-col gap-1 rounded-control p-4 ${message.author === "admin" ? "bg-canvas" : "border border-hairline bg-surface-1"}`}
                  >
                    <p className="text-caption text-ink-subtle">
                      {message.author === "admin" ? "We wrote" : "They wrote"},{" "}
                      <Moment value={message.createdAt} />
                    </p>
                    <p className="whitespace-pre-wrap break-words text-body">{message.body || "(erased)"}</p>
                  </li>
                ))}
              </ol>
            </Section>
            <Section title="Answer">
              <form
                noValidate
                className="flex flex-col gap-2"
                onSubmit={(event) => {
                  event.preventDefault();
                  if (answer.trim() === "") {
                    setAnswerError("Write the answer.");
                    return;
                  }
                  setSending(true);
                  setAnswerError(null);
                  void adminData(
                    adminApi.POST("/admin/v1/tickets/{id}/answer", {
                      headers: { "If-Match": String(ticket.version) },
                      params: { path: { id } },
                      body: { message: answer.trim(), status: after },
                    }),
                  )
                    .then(() => {
                      setAnswer("");
                      return refresh();
                    })
                    .catch((error: unknown) => setAnswerError(problemMessage(error)))
                    .finally(() => setSending(false));
                }}
              >
                <TextArea
                  name="answer"
                  label={`Emailed to ${ticket.replyTo ?? "nobody (erased)"} as ${ticketNumber(ticket.number)}`}
                  rows={6}
                  maxLength={5000}
                  value={answer}
                  onChange={(event) => setAnswer(event.target.value)}
                  error={answerError ?? undefined}
                  hint="The person reads exactly this. The audit log records that it was answered, not the words."
                />
                <SmallSelect
                  label="Then"
                  value={after}
                  onChange={(value) => setAfter(asStatus(value))}
                  options={[
                    ["waiting", "Waiting on the person"],
                    ["resolved", "Resolved"],
                    ["open", "Still open"],
                  ]}
                />
                <ActionButton
                  data-testid="send-the-answer"
                  permission="tickets.reply"
                  type="submit"
                  busy={sending}
                  className="self-start"
                  disabled={!ticket.replyTo}
                >
                  Send the answer
                </ActionButton>
              </form>
            </Section>
            <ActionSheet
              open={changing !== null}
              onOpenChange={(open) => !open && setChanging(null)}
              record={ticket}
              title="Change the status"
              change={`${ticketNumber(ticket.number)} becomes "${STATUS[changing ?? ""] ?? ""}". The person isn't emailed.`}
              confirm="Change it"
              onConfirm={async (reason) => {
                await adminData(
                  adminApi.POST("/admin/v1/tickets/{id}/status", {
                    params: { path: { id } },
                    body: { status: changing ?? "open", reason },
                  }),
                );
                await refresh();
              }}
            />
            {ticket.userId && (
              <ActionSheet
                open={exporting}
                onOpenChange={setExporting}
                title="Start their export"
                change="Everything we hold about them, emailed when ready. One a day."
                confirm="Start the export"
                onConfirm={async (reason) => {
                  await adminData(
                    adminApi.POST("/admin/v1/users/{id}/exports", {
                      params: { path: { id: ticket.userId! } },
                      body: { reason },
                    }),
                  );
                }}
              />
            )}
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}

/** For a privacy request: start their export, and where their deletion stands (never a way past its wait). */
function PrivacyRequest({ userId, onExport }: { userId: string; onExport: () => void }) {
  const deletion = useQuery({
    queryKey: [ADMIN, "deletion", userId],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/users/{id}/deletion", { params: { path: { id: userId } } })),
  });
  const request = deletion.data?.request;
  return (
    <Section
      title="Privacy request"
      testId="privacy-request"
      action={
        <ActionButton
          data-testid="start-an-export"
          permission="privacy.export"
          variant="secondary"
          onClick={onExport}
        >
          Start an export
        </ActionButton>
      }
    >
      <Facts
        items={[
          [
            "Deletion",
            !deletion.data
              ? "…"
              : !request
                ? "Never asked for"
                : request.state === "scheduled" && request.deleteAfter
                  ? `Scheduled for ${formatDay(request.deleteAfter)}`
                  : request.state.replaceAll("_", " "),
          ],
          [
            "What stops it now",
            deletion.data
              ? deletion.data.blockers.length === 0
                ? "Nothing"
                : deletion.data.blockers.join(", ")
              : "…",
          ],
        ]}
      />
      <p className="text-small text-ink-subtle">
        They delete it themselves in Account, Your data. The wait can&apos;t be skipped.
      </p>
    </Section>
  );
}
