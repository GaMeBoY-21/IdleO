import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useSearch } from "wouter";
import { Field } from "@/components/ui/Field";
import { StatusChip } from "@/components/ui/StatusChip";
import { RelativeTime } from "@/components/ui/Time";
import type { components } from "@/api/schema.gen";
import { problemMessage } from "@/lib/problems";
import { addStates } from "@/lib/states";
import { ticketNumber } from "@/lib/support";
import { ADMIN, adminApi, adminData } from "./api";
import { RecordNotes } from "./Notes";
import { RECORDS } from "./recordQueries";
import { ActionButton, useCan } from "./permissions";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";
import { ListAndRecord } from "./Split";
import { TicketFiles } from "./TicketFiles";
import {
  AdminPage,
  Cell,
  Empty,
  Facts,
  Id,
  PagedView,
  QueryView,
  Row,
  RowLink,
  Section,
  SmallSelect,
  Table,
  countOf,
} from "./ui";

type Bug = components["schemas"]["AdminBug"];
type Severity = components["schemas"]["AdminBugChange"]["severity"];

const SEVERITIES: [Severity, string][] = [
  ["critical", "Critical"],
  ["major", "Major"],
  ["minor", "Minor"],
  ["trivial", "Trivial"],
];

const STATES: [string, string][] = [
  ["new", "New"],
  ["confirmed", "Confirmed"],
  ["in_progress", "In progress"],
  ["fixed", "Fixed"],
  ["duplicate", "Duplicate"],
  ["cannot_reproduce", "Can't reproduce"],
  ["not_a_bug", "Not a bug"],
  ["wont_fix", "Won't fix"],
];

const CLOSED = ["cannot_reproduce", "not_a_bug", "wont_fix"];

const STOPS: Record<string, string> = {
  blocked: "I can't go on",
  workaround: "I can get round it",
  small: "It's small",
};

// Added by this screen's own chunk: the console's first load has no room for them.
addStates({
  bug: {
    new: { label: "New", tone: "warning" },
    confirmed: { label: "Confirmed", tone: "warning" },
    in_progress: { label: "In progress", tone: "live" },
    fixed: { label: "Fixed", tone: "success" },
    duplicate: { label: "Duplicate", tone: "neutral" },
    cannot_reproduce: { label: "Can't reproduce", tone: "neutral" },
    not_a_bug: { label: "Not a bug", tone: "neutral" },
    wont_fix: { label: "Won't fix", tone: "neutral" },
  },
  severity: {
    critical: { label: "Critical", tone: "danger" },
    major: { label: "Major", tone: "warning" },
    minor: { label: "Minor", tone: "neutral" },
    trivial: { label: "Trivial", tone: "neutral" },
  },
});

/** Bug reports (ADR 0106): each is a ticket with what a fix needs beside it, under the same number. */
export function Bugs() {
  const id = new URLSearchParams(useSearch()).get("id");
  return <ListAndRecord id={id} label="Bug" list={<BugList />} record={(open) => <BugRecord id={open} />} />;
}

/** The admins' names, for who has what: only an admin who may write notes is told them. */
function useAdmins() {
  const can = useCan();
  return useQuery({
    queryKey: [ADMIN, "mentionable"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/notes/mentionable")),
    enabled: can("notes.write"),
    staleTime: 60_000,
  });
}

function BugList() {
  const [q, setQ] = useListParam("q", "");
  const [severity, setSeverity] = useListParam("severity", "");
  const [state, setState] = useListParam("state", "");
  const [area, setArea] = useListParam("area", "");
  const [assignee, setAssignee] = useListParam("assignee", "");
  const [reported, setReported] = useListParam("reported", "");
  const [age, setAge] = useListParam("age", "");
  const [now] = useState(() => Date.now());
  const view = useListView();
  const admins = useAdmins().data?.admins ?? [];
  const asked = {
    ...(q ? { q } : {}),
    ...(severity ? { severity } : {}),
    ...(state ? { state } : {}),
    ...(area ? { area } : {}),
    ...(assignee ? { assignee } : {}),
    ...(reported ? { reported: Number(reported) } : {}),
    ...(age ? { olderThanDays: Number(age) } : {}),
    ...view,
  };
  const bugs = useInfiniteQuery({
    queryKey: [ADMIN, "bugs", asked],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/bugs", {
          params: { query: { ...asked, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  // A number, "#1042" or "1042", is that report; anything else is words of its title, as the server reads it.
  const number = /^#?(\d+)$/.exec(q.trim())?.[1];
  return (
    <AdminPage title="Bugs" count={countOf(bugs, (page) => page.bugs)}>
      <div className="list-head">
        <div className="flex flex-wrap items-end gap-4">
          <Field
            label="Number or title"
            name="q"
            type="search"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
          <SmallSelect
            label="Severity"
            value={severity}
            onChange={setSeverity}
            options={[["", "Every severity"], ...SEVERITIES]}
          />
          <SmallSelect
            label="State"
            value={state}
            onChange={setState}
            options={[["", "Every state"], ...STATES]}
          />
          <Field label="Area" name="area" value={area} onChange={(e) => setArea(e.target.value)} />
          {admins.length > 0 && (
            <SmallSelect
              label="Assignee"
              value={assignee}
              onChange={setAssignee}
              options={[["", "Anyone"], ...admins.map((a): [string, string] => [a.id, a.name])]}
            />
          )}
          <SmallSelect
            label="Reported"
            value={reported}
            onChange={setReported}
            options={[
              ["", "Any number of times"],
              ["2", "Twice or more"],
              ["5", "5 times or more"],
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
          list="bugs"
          tags={false}
          filters={{
            severity: "severity",
            state: "state",
            area: "area",
            assignee: "assignee",
            reported: "reported",
          }}
          extra={{
            ...(number ? { number } : q ? { words: q } : {}),
            ...(age ? { before: new Date(now - Number(age) * 86_400_000).toISOString() } : {}),
          }}
        />
      </div>
      <PagedView
        query={bugs}
        what="bugs"
        items={(page) => page.bugs}
        empty={<Empty title="No bug reports" />}
      >
        {(rows) => (
          <Table
            caption="Bugs"
            list="bugs"
            sorts={{ Bug: "number", Severity: "severity", Reported: "reported", Arrived: "createdAt" }}
            columns={["Bug", "Title", "Severity", "State", "Area", "Reported", "Assignee", "Arrived"]}
          >
            {rows.map((bug) => (
              <Row key={bug.id}>
                <Cell>
                  <RowLink href={`/admin/bugs/?id=${bug.id}`}>{ticketNumber(bug.number)}</RowLink>
                </Cell>
                <Cell>
                  <span translate="no">{bug.title || "(erased)"}</span>
                </Cell>
                <Cell>
                  <StatusChip size="sm" domain="severity" state={bug.severity} />
                </Cell>
                <Cell>
                  <StatusChip size="sm" domain="bug" state={bug.state} />
                </Cell>
                <Cell>{bug.area ?? "—"}</Cell>
                <Cell>{bug.reported}</Cell>
                <Cell>
                  {bug.assignee
                    ? (admins.find((a) => a.id === bug.assignee)?.name ?? <Id value={bug.assignee} />)
                    : "—"}
                </Cell>
                <Cell>
                  <RelativeTime value={bug.createdAt} />
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
    </AdminPage>
  );
}

function Words({ title, words }: { title: string; words: string | null | undefined }) {
  return words ? (
    <div className="flex flex-col gap-1">
      <h3 className="text-small font-medium">{title}</h3>
      <p className="whitespace-pre-wrap break-words text-body" translate="no">
        {words}
      </p>
    </div>
  ) : null;
}

function BugRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const bug = useQuery(RECORDS.bug(id));
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN, "bug", id] });
  return (
    <AdminPage
      title="Bug"
      name={bug.data ? `${ticketNumber(bug.data.number)} · ${bug.data.title}` : null}
      trail={[{ label: "Bugs", href: "/admin/bugs/" }]}
    >
      <QueryView query={bug} what="this bug">
        {(found) => (
          <>
            <Facts
              items={[
                ["State", <StatusChip key="state" size="sm" domain="bug" state={found.state} />],
                [
                  "Severity",
                  <StatusChip key="severity" size="sm" domain="severity" state={found.severity} />,
                ],
                ["Stops them", found.stops ? (STOPS[found.stops] ?? found.stops) : "Not said"],
                [
                  "The conversation",
                  <RowLink key="ticket" href={`/admin/tickets/?id=${found.id}`}>
                    Ticket {ticketNumber(found.number)}
                  </RowLink>,
                ],
                [
                  "Duplicate of",
                  found.main ? (
                    <RowLink key="main" href={`/admin/bugs/?id=${found.main.id}`}>
                      {ticketNumber(found.main.number)}
                    </RowLink>
                  ) : (
                    "—"
                  ),
                ],
                [
                  "Link",
                  found.link ? (
                    <a key="link" href={found.link} className="underline" target="_blank" rel="noreferrer">
                      On GitHub
                    </a>
                  ) : (
                    "—"
                  ),
                ],
              ]}
            />
            <Section title="What they said">
              <div className="flex flex-col gap-4">
                <Words title="What happened" words={found.description || "(erased)"} />
                <Words title="What they expected" words={found.expected} />
                <Words title="Steps" words={found.steps} />
                <TicketFiles ticket={found.id} files={found.attachments} />
              </div>
            </Section>
            <Section title="Where it happened">
              <Facts
                items={[
                  ["Site", found.context.site ?? "—"],
                  ["Page", found.context.page ?? "—"],
                  ["Version", found.context.appVersion ?? "—"],
                  ["Browser", found.context.browser ?? "—"],
                  ["System", found.context.system ?? "—"],
                  ["Window", found.context.windowSize ?? "—"],
                  ["Language", found.context.language ?? "—"],
                  ["Error", found.context.errorType ?? "—"],
                  ["Trace", found.context.traceId ?? "—"],
                ]}
              />
            </Section>
            <Decide key={found.version} bug={found} onSaved={refresh} />
            {found.duplicates.length > 0 && (
              <Section title="Reported again">
                <ul className="flex flex-col gap-1">
                  {found.duplicates.map((other) => (
                    <li key={other.id}>
                      <RowLink href={`/admin/bugs/?id=${other.id}`}>
                        {ticketNumber(other.number)} · {other.title}
                      </RowLink>
                    </li>
                  ))}
                </ul>
              </Section>
            )}
            <RecordNotes subject="ticket" id={found.id} />
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}

/** What an admin decides, saved as one: severity, state and what goes with it, area, who has it, the GitHub link. */
function Decide({ bug, onSaved }: { bug: Bug; onSaved: () => Promise<void> }) {
  const [severity, setSeverity] = useState<Severity>(bug.severity);
  const [state, setState] = useState<string>(bug.state);
  const [reason, setReason] = useState(bug.reason ?? "");
  const [fixedIn, setFixedIn] = useState(bug.fixedIn ?? "");
  const [area, setArea] = useState(bug.area ?? "");
  const [assignee, setAssignee] = useState(bug.assignee ?? "");
  const [main, setMain] = useState(bug.main?.id ?? "");
  const [link, setLink] = useState(bug.link ?? "");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const others = [...(bug.main ? [bug.main] : []), ...bug.likely.filter((one) => one.id !== bug.main?.id)];
  const same = (one: (typeof others)[number]) =>
    "sameError" in one && one.sameError
      ? " (same error)"
      : "samePage" in one && one.samePage
        ? " (same page)"
        : "";
  return (
    <Section title="Decide">
      <form
        noValidate
        className="flex flex-col items-start gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          setSaving(true);
          setError(null);
          void adminData(
            adminApi.POST("/admin/v1/bugs/{id}", {
              headers: { "If-Match": String(bug.version) },
              params: { path: { id: bug.id } },
              body: {
                severity,
                state,
                reason: CLOSED.includes(state) ? reason.trim() || null : null,
                fixedIn: state === "fixed" ? fixedIn.trim() || null : null,
                area: area.trim() || null,
                assignee: assignee || null,
                duplicateOf: state === "duplicate" ? main || null : null,
                link: link.trim() || null,
              },
            }),
          )
            .then(onSaved)
            .catch((failed: unknown) => setError(problemMessage(failed)))
            .finally(() => setSaving(false));
        }}
      >
        <div className="flex flex-wrap items-end gap-4">
          <SmallSelect
            label="Severity"
            name="severity"
            value={severity}
            onChange={(value) => setSeverity(value as Severity)}
            options={SEVERITIES}
          />
          <SmallSelect label="State" name="state" value={state} onChange={setState} options={STATES} />
          <SmallSelect
            label="Assignee"
            name="assignee"
            value={assignee}
            onChange={setAssignee}
            options={[["", "Nobody"], ...bug.assignees.map((a): [string, string] => [a.id, a.name])]}
          />
          <Field
            label="Area"
            name="area"
            maxLength={60}
            value={area}
            onChange={(e) => setArea(e.target.value)}
          />
        </div>
        {state === "duplicate" && (
          <SmallSelect
            label="The main report (likeliest first)"
            name="duplicateOf"
            value={main}
            onChange={setMain}
            options={[
              ["", others.length === 0 ? "No likely report found" : "Choose…"],
              ...others.map((one): [string, string] => [
                one.id,
                `${ticketNumber(one.number)} ${one.title}${same(one)}`,
              ]),
            ]}
          />
        )}
        {state === "fixed" && (
          <Field
            label="Which release takes the fix"
            name="fixedIn"
            maxLength={64}
            value={fixedIn}
            onChange={(e) => setFixedIn(e.target.value)}
          />
        )}
        {CLOSED.includes(state) && (
          <Field
            label="Why it's closed"
            name="reason"
            maxLength={500}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
          />
        )}
        <Field
          label="Commit, issue or pull request on GitHub"
          name="link"
          type="url"
          maxLength={200}
          className="w-full"
          hint="The repository is public: never put the person's words or screenshot there."
          value={link}
          onChange={(e) => setLink(e.target.value)}
        />
        {error && (
          <p role="alert" className="text-small text-danger">
            {error}
          </p>
        )}
        <ActionButton data-testid="save-bug" permission="bugs.manage" type="submit" busy={saving}>
          Save
        </ActionButton>
      </form>
    </Section>
  );
}
