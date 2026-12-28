import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type ReactNode } from "react";
import { StatusChip, Tag } from "@/components/ui/StatusChip";
import { useSearch } from "wouter";
import { TextArea } from "@/components/ui/Inputs";
import { Money } from "@/components/ui/Money";
import { Moment, RelativeTime } from "@/components/ui/Time";
import { problemMessage } from "@/lib/problems";
import { formatDateTime } from "@/lib/time";
import { ActionSheet } from "./ActionSheet";
import {
  ADMIN,
  adminApi,
  adminData,
  type AbuseDetail,
  type AbuseSummary,
  type BlocklistAddition,
} from "./api";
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
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { ListScope, useListQuery, useListParam, useListView } from "./listView";

const BUILD_COLUMNS = ["Program", "Build", "What it is", "Reason", "Added", "State", ""];

/** What a signal is, in the admin's words. */
const SIGNALS: Record<string, string> = {
  process_name: "A program with a listed name ran",
  process_hash: "A listed build ran (by its hash)",
  pool_lookup: "The job looked up a mining pool",
  connection_drops: "Its new connections were dropped for 5 minutes running",
  mining_pattern: "Its numbers look like mining for 15 minutes",
  linked_accounts: "Its renter and its host share a device, a PAN or a UPI ID",
  rents_one_host: "Its renter and its host rent mostly to each other",
  test_wrong: "Our test job on this laptop gave a wrong answer, or none",
  test_slow: "Our test job on this laptop was far too slow for its GPU",
  no_trace: "Charged minutes, and nothing reached storage",
  gpu_idle: "Charged minutes with no GPU use",
};

const ACTIONS: Record<string, string> = {
  none: "Nothing was done by itself",
  stopped: "The runner stopped the session",
  suspended: "The runner stopped the session and the account was suspended",
};

const STATE: Record<string, string> = { open: "Open", confirmed: "Confirmed", cleared: "Cleared" };

/**
 * Abuse (ADR 0038): the sessions a host's runner flagged or stopped for software no renter may run on a host's GPU. Open
 * items first, oldest first. One opens with every signal on it, what the job did each minute and what the session cost;
 * an admin confirms it (the suspension stays, perhaps a ban, which only clearing lifts), clears it (the account is back
 * and the session's charge is refunded) or adds a note. Only a stop ever suspended anyone: a name, a first look-up, dropped
 * connections and a pattern of numbers tell an admin and stop nothing.
 */
export function Abuse() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord
      id={id}
      label="Abuse review"
      list={<AbuseQueue />}
      record={(open) => <AbuseRecord id={open} />}
    />
  );
}

function StatePill({ item }: { item: Pick<AbuseSummary, "state" | "banned"> }) {
  return (
    <StatusChip
      size="sm"
      domain="abuse"
      state={item.state}
      label={item.banned ? `${STATE[item.state] ?? item.state}, banned` : undefined}
    />
  );
}

function AbuseQueue() {
  const [state, setState] = useListParam("state", "open");
  const view = useListView();
  const items = useInfiniteQuery({
    queryKey: [ADMIN, "abuse", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/abuse", {
          params: { query: { state, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Abuse" count={countOf(items, (page) => page.items)}>
      <div className="list-head">
        <SmallSelect
          label="Show"
          value={state}
          onChange={setState}
          options={[
            ["open", "Open"],
            ["confirmed", "Confirmed"],
            ["cleared", "Cleared"],
            ["all", "All"],
          ]}
        />
        <ListBar list="abuse" extra={state === "all" ? {} : { state }} />
      </div>
      <PagedView
        query={items}
        what="the abuse reviews"
        items={(page) => page.items}
        empty={<Empty title="No flagged sessions" />}
      >
        {(rows) => (
          <Table
            caption="Abuse reviews"
            list="abuse"
            sorts={{ Since: "createdAt", State: "state" }}
            columns={["Review", "State", "What was seen", "Renter", "Host", "Since", ""]}
          >
            {rows.map((item) => (
              <Row key={item.id}>
                <Cell>
                  <Id value={item.id} page="abuse" />
                </Cell>
                <Cell>
                  <StatePill item={item} />
                </Cell>
                <Cell>
                  {item.kinds.map((kind) => SIGNALS[kind] ?? kind).join("; ")}
                  {item.action !== "none" && (
                    <span className="block text-ink-subtle">{ACTIONS[item.action]}</span>
                  )}
                </Cell>
                <Cell>
                  <Id value={item.renterId} page="user" />
                </Cell>
                <Cell>{item.hostId ? <Id value={item.hostId} page="host" /> : "—"}</Cell>
                <Cell>
                  <RelativeTime value={item.createdAt} />
                </Cell>
                <Cell>
                  <RowLink href={`/admin/abuse/?id=${item.id}`}>
                    Open<span className="sr-only"> review {item.id}</span>
                  </RowLink>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
      <ListScope.Provider value="builds">
        <WaitingBuilds />
      </ListScope.Provider>
    </AdminPage>
  );
}

type Decision = "confirm" | "ban" | "clear" | null;

/** What a listed program is for, as the blocklist file says it. */
const KINDS: [string, string][] = [
  ["miner", "A cryptocurrency miner"],
  ["password_cracker", "A password cracker"],
];

/**
 * The builds of flagged programs that a confirmed review saw, each with "Add to the blocklist": the runner worked out the
 * executable's SHA-256 when the program's name was listed, so an admin who confirms the session can list that exact build
 * and stop it by hash under any name (ADR 0038, ADR 0041).
 */
function LearnableBuilds({ found, itemId }: { found: AbuseDetail; itemId: string }) {
  const client = useQueryClient();
  const additions = useQuery({
    queryKey: [ADMIN, "blocklist-additions"],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/abuse/blocklist-additions", { params: { query: { limit: 200 } } })),
  });
  const [adding, setAdding] = useState<{ sha256: string; name: string } | null>(null);
  const [kind, setKind] = useState("miner");
  if (found.item.state !== "confirmed") {
    return null;
  }
  const builds = found.signals.filter((signal) => signal.kind === "process_name" && signal.sha256 !== "");
  if (builds.length === 0) {
    return (
      <Section title="Blocklist">
        <Empty title="No build to add">No hash: the runner couldn&apos;t read the program.</Empty>
      </Section>
    );
  }
  const waiting = new Set(additions.data?.additions.map((entry) => entry.sha256));
  return (
    <Section title="Blocklist">
      <ul className="flex flex-col gap-2 text-small">
        {builds.map((signal) => (
          <li key={signal.sha256} className="flex flex-wrap items-center gap-x-4 gap-y-2">
            <span className="font-medium">{signal.detail}</span>
            <span className="tabular break-all text-ink-subtle">{signal.sha256}</span>
            {waiting.has(signal.sha256) ? (
              <Tag>On the list to publish</Tag>
            ) : (
              <ActionButton
                permission="abuse.blocklist"
                variant="secondary"
                onClick={() => setAdding({ sha256: signal.sha256, name: signal.detail })}
                data-testid="add-to-blocklist"
              >
                Add this program&apos;s hash to the blocklist
              </ActionButton>
            )}
          </li>
        ))}
      </ul>
      {adding !== null && (
        <ActionSheet
          open
          onOpenChange={(next) => !next && setAdding(null)}
          record={found.item}
          title={`Add ${adding.name}'s build to the blocklist?`}
          change={`From the next signed blocklist, a session whose program has this exact build (${adding.sha256.slice(0, 12)}…) is stopped, whatever its name. It waits until an operator signs and publishes the list.`}
          confirm="Add to the blocklist"
          extra={
            <SmallSelect label="What it is" name="what" value={kind} onChange={setKind} options={KINDS} />
          }
          onConfirm={async (reason) => {
            await adminData(
              adminApi.POST("/admin/v1/abuse/{id}/blocklist", {
                params: { path: { id: itemId } },
                body: {
                  sha256: adding.sha256,
                  kind: kind === "password_cracker" ? "password_cracker" : "miner",
                  reason,
                },
              }),
            );
            await client.invalidateQueries({ queryKey: [ADMIN] });
          }}
        />
      )}
    </Section>
  );
}

/** Builds waiting to go on the signed blocklist, and which the published list already names; each can be taken back. */
function WaitingBuilds() {
  const client = useQueryClient();
  const view = useListView();
  const additions = useListQuery([ADMIN, "blocklist-additions", view], "additions", (cursor?: string) =>
    adminData(
      adminApi.GET("/admin/v1/abuse/blocklist-additions", {
        params: { query: { ...view, ...(cursor ? { cursor } : {}) } },
      }),
    ),
  );
  const [removing, setRemoving] = useState<BlocklistAddition | null>(null);
  return (
    <Section title="Blocklist additions" action={<ListBar list="blocklist-additions" tags={false} />}>
      <QueryView
        query={additions}
        what="the blocklist additions"
        isEmpty={(data) => data.additions.length === 0}
        empty={<Empty title="Nothing waiting" />}
      >
        {(data) => (
          <Table
            caption="Blocklist additions"
            list="blocklist-additions"
            sorts={{ Added: "createdAt", Name: "name" }}
            columns={BUILD_COLUMNS}
          >
            {data.additions.map((entry) => (
              <Row key={entry.id}>
                <Cell>{entry.name}</Cell>
                <Cell className="tabular break-all">{entry.sha256.slice(0, 16)}…</Cell>
                <Cell>{KINDS.find(([value]) => value === entry.kind)?.[1] ?? entry.kind}</Cell>
                <Cell>{entry.reason}</Cell>
                <Cell>
                  <RelativeTime value={entry.createdAt} />
                </Cell>
                <Cell>{entry.published ? "In the published list" : "Waiting to be published"}</Cell>
                <Cell>
                  <ActionButton
                    permission="abuse.blocklist"
                    variant="secondary"
                    onClick={() => setRemoving(entry)}
                    data-testid="take-back"
                  >
                    Take back
                    <span className="sr-only"> {entry.name}</span>
                  </ActionButton>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
      {removing !== null && (
        <ActionSheet
          open
          onOpenChange={(next) => !next && setRemoving(null)}
          record={removing}
          title={`Take ${removing.name}'s build off the blocklist?`}
          change={
            removing.published
              ? "It leaves the list the next time an operator publishes one."
              : "It is not published yet: it is simply left out of the next signed list."
          }
          confirm="Take it back"
          destructive
          onConfirm={async (reason) => {
            await adminData(
              adminApi.POST("/admin/v1/abuse/blocklist-additions/{additionId}/remove", {
                params: { path: { additionId: removing.id } },
                body: { reason },
              }),
            );
            await client.invalidateQueries({ queryKey: [ADMIN] });
          }}
        />
      )}
    </Section>
  );
}

function AbuseRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const detail = useQuery({
    queryKey: [ADMIN, "abuse-item", id],
    queryFn: () => adminData(adminApi.GET("/admin/v1/abuse/{id}", { params: { path: { id } } })),
  });
  const [deciding, setDeciding] = useState<Decision>(null);
  const [note, setNote] = useState("");
  const [noteError, setNoteError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN] });
  return (
    <AdminPage title="Abuse review" trail={[{ label: "Abuse", href: "/admin/abuse/" }]}>
      <QueryView query={detail} what="this review">
        {(found) => (
          <>
            <Summary
              found={found}
              decision={
                found.item.state !== "cleared" && (
                  <div className="flex flex-wrap gap-2">
                    {found.item.state === "open" && (
                      <ActionButton
                        data-testid="confirm"
                        permission="abuse.decide"
                        variant="secondary"
                        onClick={() => setDeciding("confirm")}
                      >
                        {found.item.aboutLaptop ? "Confirm" : "Keep the suspension"}
                      </ActionButton>
                    )}
                    {!found.item.banned && !found.item.aboutLaptop && (
                      <ActionButton
                        data-testid="confirm-and-ban"
                        permission="abuse.decide"
                        variant="secondary"
                        onClick={() => setDeciding("ban")}
                      >
                        Confirm and ban
                      </ActionButton>
                    )}
                    <ActionButton
                      data-testid="clear-and-refund"
                      permission="abuse.clear"
                      variant="primary"
                      onClick={() => setDeciding("clear")}
                    >
                      {found.item.aboutLaptop ? "Clear" : "Clear and refund"}
                    </ActionButton>
                  </div>
                )
              }
            />
            <ActionSheet
              open={deciding === "confirm" || deciding === "ban"}
              onOpenChange={(next) => !next && setDeciding(null)}
              record={found.item}
              typed={deciding === "ban" ? found.item.id.slice(0, 8) : undefined}
              title={
                found.item.aboutLaptop
                  ? "Confirm this review?"
                  : deciding === "ban"
                    ? "Confirm and ban this account?"
                    : "Keep the suspension?"
              }
              change={
                found.item.aboutLaptop
                  ? "What it found stands. A laptop that failed our test job stays without new jobs, and its unpaid earnings stay held, until this review is cleared. To do more, open its host."
                  : deciding === "ban"
                    ? "The account is banned until this review is cleared. They can still see their data, delete the account and write to us."
                    : "The suspension stays. Nothing else changes; you can ban the account later."
              }
              confirm={
                found.item.aboutLaptop
                  ? "Confirm"
                  : deciding === "ban"
                    ? "Confirm and ban"
                    : "Keep the suspension"
              }
              destructive={deciding === "ban"}
              onConfirm={async (reason) => {
                await adminData(
                  adminApi.POST("/admin/v1/abuse/{id}/confirm", {
                    params: { path: { id } },
                    body: { ban: deciding === "ban", reason },
                  }),
                );
                await refresh();
              }}
            />
            <ActionSheet
              open={deciding === "clear"}
              onOpenChange={(next) => !next && setDeciding(null)}
              record={found.item}
              title={
                found.item.aboutLaptop
                  ? "Clear this review of the laptop?"
                  : "Clear this review and refund the session?"
              }
              change={
                found.item.aboutLaptop ? (
                  "If our test job stopped this laptop, it gets jobs again and its held earnings are let go. Nothing is refunded, and its renter's account doesn't change."
                ) : (
                  <>
                    The account is reinstated (a ban lifts here and only here), and the{" "}
                    <Money paise={found.paidPaise} currency={found.currency} /> the session cost is refunded
                    to the renter&apos;s credit, from the platform&apos;s commission first and then the
                    host&apos;s share. The host is not refunded anything they weren&apos;t charged: the refund
                    is in one ledger transaction.
                  </>
                )
              }
              confirm={found.item.aboutLaptop ? "Clear" : "Clear and refund"}
              onConfirm={async (reason) => {
                await adminData(
                  adminApi.POST("/admin/v1/abuse/{id}/clear", { params: { path: { id } }, body: { reason } }),
                );
                await refresh();
              }}
            />
            <LearnableBuilds found={found} itemId={id} />
            <Section title="Add a note">
              <form
                noValidate
                className="flex flex-col gap-2"
                onSubmit={(event) => {
                  event.preventDefault();
                  if (note.trim().length < 5) {
                    setNoteError("Write at least 5 characters.");
                    return;
                  }
                  setSaving(true);
                  setNoteError(null);
                  void adminData(
                    adminApi.POST("/admin/v1/abuse/{id}/notes", {
                      headers: { "If-Match": String(found.item.version) },
                      params: { path: { id } },
                      body: { note: note.trim() },
                    }),
                  )
                    .then(() => {
                      setNote("");
                      return refresh();
                    })
                    .catch((error: unknown) => setNoteError(problemMessage(error)))
                    .finally(() => setSaving(false));
                }}
              >
                <TextArea
                  name="note"
                  label="Note"
                  rows={3}
                  maxLength={500}
                  value={note}
                  onChange={(event) => setNote(event.target.value)}
                  error={noteError ?? undefined}
                  hint="The note is its own reason in the audit log. No email or address."
                />
                <ActionButton
                  data-testid="add-the-note"
                  permission="abuse.decide"
                  type="submit"
                  variant="secondary"
                  busy={saving}
                  className="self-start"
                >
                  Add the note
                </ActionButton>
              </form>
            </Section>
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}

function Summary({ found, decision }: { found: AbuseDetail; decision: ReactNode }) {
  const { item } = found;
  return (
    <>
      <Facts
        items={[
          ["State", <StatePill key="state" item={item} />],
          ["About", item.aboutLaptop ? "The laptop" : "The renter"],
          ["Done by itself", ACTIONS[item.action] ?? item.action],
          ["Renter", <Id key="renter" value={item.renterId} page="user" />],
          ["Host", item.hostId ? <Id key="host" value={item.hostId} page="host" /> : "—"],
          ["Session", <Id key="session" value={item.sessionId} page="session" />],
          ["What the renter paid", <Money key="paid" paise={found.paidPaise} currency={found.currency} />],
          [
            "Refunded by clearing",
            found.refundedPaise == null ? (
              "—"
            ) : (
              <Money key="refunded" paise={found.refundedPaise} currency={found.currency} />
            ),
          ],
          [
            "Settled",
            item.resolvedAt ? `${formatDateTime(item.resolvedAt)}: ${item.resolution ?? ""}` : "Not yet",
          ],
        ]}
      />
      {decision}
      <Section title="What was seen">
        <ol className="flex flex-col gap-2 text-small">
          {found.signals.map((signal, index) => (
            <li key={`${signal.at}-${index}`} className="flex flex-wrap gap-x-2">
              <Moment value={signal.at} className="tabular text-ink-subtle" />
              <span className="font-medium">{SIGNALS[signal.kind] ?? signal.kind}</span>
              <span className="break-all text-ink-subtle">
                {signal.detail}
                {signal.sha256 ? ` (${signal.sha256})` : ""}
                {signal.count > 0 ? ` (${signal.count})` : ""}
                {signal.stopped ? " — the runner stopped the session" : ""}
              </span>
            </li>
          ))}
        </ol>
      </Section>
      {found.behaviour.length > 0 && (
        <Section title="What the job did each minute">
          <Table
            caption="Behaviour"
            name="behaviour"
            columns={[
              "Minute",
              "GPU %",
              "GPU memory %",
              "PCIe KB/s",
              "Sent",
              "Received",
              "Lines printed",
              "Dropped",
            ]}
          >
            {found.behaviour.map((minute) => (
              <Row key={minute.minuteIndex}>
                <Cell>{minute.minuteIndex}</Cell>
                <Cell>{minute.gpuPercent}</Cell>
                <Cell>{minute.memoryPercent}</Cell>
                <Cell>{minute.pcieKbPerSecond}</Cell>
                <Cell>{minute.networkOutBytes}</Cell>
                <Cell>{minute.networkInBytes}</Cell>
                <Cell>{minute.printedLines}</Cell>
                <Cell>{minute.connectionsDropped}</Cell>
              </Row>
            ))}
          </Table>
          <p className="text-caption text-ink-subtle">
            The last 60 minutes. A miner runs the GPU hard on little memory, bus and network; training
            doesn&apos;t. These numbers only prompt a look.
          </p>
        </Section>
      )}
      {found.notes.length > 0 && (
        <Section title="Notes">
          <ol className="flex flex-col gap-2">
            {found.notes.map((note, index) => (
              <li key={`${note.at}-${index}`} className="flex flex-col gap-1 rounded-control bg-canvas p-4">
                <p className="text-caption text-ink-subtle">
                  <Moment value={note.at} />
                </p>
                <p className="whitespace-pre-wrap break-words text-body">{note.note || "(erased)"}</p>
              </li>
            ))}
          </ol>
        </Section>
      )}
    </>
  );
}
