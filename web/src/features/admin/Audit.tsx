import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { count } from "@/lib/format";
import { useState } from "react";
import { Banner } from "@/components/ui/Banner";
import { RelativeTime } from "@/components/ui/Time";
import { dayEnd, midnight } from "@/lib/time";
import { ADMIN, adminApi, adminData, type AuditStanding } from "./api";
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { ListScope, useListView } from "./listView";
import {
  AdminPage,
  Below,
  Cell,
  Empty,
  PagedView,
  Row,
  Section,
  SmallField,
  Table,
  QueryView,
  Problem,
  countOf,
} from "./ui";
import { Reveal } from "./Reveal";
import { actionWords, changeWords } from "./words";

const ACCESS_COLUMNS = ["When", "Admin", "Whose", "Field", "Why"];

/**
 * The audit log (ADR 0027, ADR 0051): every privileged action, newest first, read only. Filtered by who (part of a name,
 * or a user id), what (an action, or the start of one: `host.`), the target, the dates, the approval and the request.
 */
export function Audit() {
  const view = useListView();
  const empty = { actor: "", action: "", targetId: "", approvalId: "", requestId: "", from: "", to: "" };
  const [form, setForm] = useState(empty);
  const [asked, setAsked] = useState(form);
  // The days are the reader's own, and "to" a day has that day in it.
  const range = { from: midnight(asked.from), to: dayEnd(asked.to) };
  const set = (field: keyof typeof form) => (value: string) => setForm({ ...form, [field]: value });
  const entries = useInfiniteQuery({
    queryKey: [ADMIN, "audit", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/audit", {
          params: {
            query: {
              ...(asked.actor ? { actor: asked.actor } : {}),
              ...(asked.action ? { action: asked.action } : {}),
              ...(asked.targetId ? { targetId: asked.targetId } : {}),
              ...(asked.approvalId ? { approvalId: asked.approvalId } : {}),
              ...(asked.requestId ? { requestId: asked.requestId } : {}),
              ...(range.from ? { from: range.from } : {}),
              ...(range.to ? { to: range.to } : {}),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  const columns = ["When", "Who", "Action", "Target", "Reason", "Before", "After", "From"];
  return (
    <AdminPage title="Audit log" count={countOf(entries, (page) => page.entries)}>
      <Standing />
      <FilterBar
        onSubmit={() =>
          setAsked(
            Object.fromEntries(
              Object.entries(form).map(([field, value]) => [field, value.trim()]),
            ) as typeof form,
          )
        }
      >
        <SmallField label="Who" name="actor" value={form.actor} onChange={set("actor")} placeholder="nikki" />
        <SmallField
          label="Action"
          name="action"
          value={form.action}
          onChange={set("action")}
          placeholder="credit."
        />
        <SmallField label="Target id" value={form.targetId} onChange={set("targetId")} width="w-72" />
        <SmallField
          label="Approval"
          takes="id"
          value={form.approvalId}
          onChange={set("approvalId")}
          width="w-72"
        />
        <SmallField label="Request" value={form.requestId} onChange={set("requestId")} width="w-72" />
        <SmallField label="From" takes="day" value={form.from} onChange={set("from")} />
        <SmallField label="To" name="to" takes="day" value={form.to} onChange={set("to")} />
      </FilterBar>
      <Section
        title="Entries"
        action={
          <ListBar
            list="audit"
            tags={false}
            extra={Object.fromEntries(
              Object.entries({
                actor: asked.actor,
                action: asked.action,
                targetId: asked.targetId,
                approvalId: asked.approvalId,
                requestId: asked.requestId,
                from: range.from ?? "",
                to: range.to ?? "",
              }).filter(([, value]) => value),
            )}
          />
        }
      >
        <PagedView
          query={entries}
          what="the audit log"
          items={(page) => page.entries}
          empty={<Empty title="No entries match" />}
        >
          {(rows) => (
            <Table
              caption="Audit log"
              list="audit"
              sorts={{ When: "createdAt", Action: "action" }}
              columns={columns}
            >
              {rows.map((entry) => (
                <Row key={entry.id}>
                  <Cell>
                    <RelativeTime value={entry.createdAt} />
                  </Cell>
                  <Cell>
                    {entry.actorName}
                    <span className="block text-caption text-ink-subtle">{entry.actorKind}</span>
                  </Cell>
                  <Cell className="font-medium">
                    <span title={entry.action} translate="no">
                      {actionWords(entry.action)}
                    </span>
                  </Cell>
                  <Cell>
                    {entry.targetType}
                    <span
                      className="tabular block max-w-48 truncate text-caption text-ink-subtle"
                      title={entry.targetId}
                    >
                      {entry.targetId}
                    </span>
                  </Cell>
                  <Cell className="max-w-64">{entry.reason}</Cell>
                  <Cell className="max-w-64 text-caption break-words">
                    <span translate="no">{changeWords(entry.before)}</span>
                  </Cell>
                  <Cell className="max-w-64 text-caption break-words">
                    <span translate="no">{changeWords(entry.after)}</span>
                  </Cell>
                  <Cell className="tabular max-w-48 text-caption break-all">
                    {entry.ip ? <Reveal field="audit_ip" id={entry.id} masked={entry.ip} /> : "—"}
                    {entry.requestId && (
                      <span className="block text-ink-subtle">Request {entry.requestId}</span>
                    )}
                    {entry.approvalId && (
                      <span className="block text-ink-subtle">Approval {entry.approvalId}</span>
                    )}
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
        </PagedView>
      </Section>
      <Below query={entries}>
        <ListScope.Provider value="access">
          <AccessLog />
        </ListScope.Provider>
      </Below>
    </AdminPage>
  );
}

/** How the log stands: its chain's latest check, a button to check it now, and the newest day copied off site. */
function Standing() {
  const client = useQueryClient();
  const standing = useQuery({
    queryKey: [ADMIN, "audit-standing"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/audit/standing")),
  });
  const [checking, setChecking] = useState(false);
  const [problem, setProblem] = useState<unknown>(null);
  const check = async () => {
    setChecking(true);
    setProblem(null);
    try {
      await adminData(adminApi.POST("/admin/v1/audit/verify"));
      await client.invalidateQueries({ queryKey: [ADMIN, "audit-standing"] });
    } catch (failed) {
      setProblem(failed);
    } finally {
      setChecking(false);
    }
  };
  return (
    <Section
      title="The chain"
      action={
        <ActionButton
          data-testid="check-the-chain"
          permission="audit.read"
          variant="secondary"
          busy={checking}
          onClick={() => void check()}
        >
          Check the chain now
        </ActionButton>
      }
    >
      <Problem error={problem} />
      <QueryView query={standing} what="how the audit log stands">
        {(found: AuditStanding) => (
          <div className="flex flex-col gap-2 text-small">
            {found.latestCheck ? (
              found.latestCheck.intact ? (
                <Banner tone="info" testId="chain-intact">
                  Intact: {found.latestCheck.rows.toLocaleString("en-IN")} rows checked in{" "}
                  {found.latestCheck.tookMs} ms, <RelativeTime value={found.latestCheck.checkedAt} />.
                </Banner>
              ) : (
                <Banner tone="danger" testId="chain-broken">
                  Broken at row {found.latestCheck.brokenSeq}: {found.latestCheck.detail}. Follow the audit
                  chain runbook, and change nothing.
                </Banner>
              )
            ) : (
              <p className="text-ink-subtle">It hasn&apos;t been checked yet.</p>
            )}
            <p className="text-ink-subtle">
              {found.copies[0]
                ? `Newest off-site copy: ${found.copies[0].day}, ${count(found.copies[0].rows, "row")}.`
                : "No day has been copied off site yet."}
            </p>
          </div>
        )}
      </QueryView>
    </Section>
  );
}

/** Who viewed or revealed whose data (ADR 0051): for whoever reads this log. */
function AccessLog() {
  const [subject, setSubject] = useState("");
  const [asked, setAsked] = useState("");
  const view = useListView();
  const entries = useInfiniteQuery({
    queryKey: [ADMIN, "access-log", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/personal-data/access-log", {
          params: {
            query: {
              ...(asked ? { subject: asked } : {}),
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
    <Section title="Access to personal data">
      <div className="list-head">
        <FilterBar onSubmit={() => setAsked(subject.trim())}>
          <SmallField label="Person's id" takes="id" value={subject} onChange={setSubject} width="w-72" />
        </FilterBar>
        <ListBar list="access-log" tags={false} extra={asked ? { subject: asked } : {}} />
      </div>
      <PagedView
        query={entries}
        what="the access log"
        items={(page) => page.entries}
        empty={<Empty title="No entries match" />}
      >
        {(rows) => (
          <Table
            caption="Access log"
            list="access-log"
            sorts={{ When: "at", Field: "field" }}
            columns={ACCESS_COLUMNS}
          >
            {rows.map((entry) => (
              <Row key={entry.id}>
                <Cell>
                  <RelativeTime value={entry.at} />
                </Cell>
                <Cell className="tabular text-caption break-all">{entry.adminId}</Cell>
                <Cell className="tabular text-caption break-all">{entry.subjectUserId ?? "—"}</Cell>
                <Cell className="font-medium">{entry.field}</Cell>
                <Cell className="max-w-64">{entry.reason}</Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
    </Section>
  );
}
