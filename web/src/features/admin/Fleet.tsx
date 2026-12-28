import { StatGrid, StatTile } from "@/components/ui/KeyValues";
import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { useState } from "react";
import { StatusChip, Tag } from "@/components/ui/StatusChip";
import type { components } from "@/api/schema.gen";
import { RelativeTime } from "@/components/ui/Time";
import { formatDateTime } from "@/lib/time";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { ListBar } from "./Lists";
import { ListScope, useListParams, useListView, useDraft } from "./listView";
import { ActionButton } from "./permissions";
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
} from "./ui";

type Rollout = components["schemas"]["AdminRollout"];
type Count = components["schemas"]["AdminFleetCount"];
type Version = components["schemas"]["AdminAgentVersion"];
type Mark = "blocked" | "must_update" | "none";

const STANDS: Record<string, string> = {
  current: "Current",
  supported: "Supported",
  must_update: "Must update",
  blocked: "Blocked",
};

const COLUMNS = [
  "Host",
  "Agent",
  "Distro",
  "GPU",
  "Driver",
  "Self-tests",
  "Reconnects a day",
  "Blocklist",
  "Last seen",
  "",
];
const STEPS = ["5", "25", "50", "100"] as const;

/** A version as an admin reads it: a blocklist's, which is the moment it was published, as that date and time in India. */
const versionWords = (value: string) => (/^\d{4}-\d{2}-\d{2}T/.test(value) ? formatDateTime(value) : value);

/**
 * The fleet (ADR 0056): every host by agent, distribution, GPU and driver version, its self-tests and reconnects and the
 * blocklist it holds, on the list engine, so it filters, saves and exports; the staged rollouts of the Windows app, paused
 * at once or widened by an approved request; and a notice to the owners of the hosts listed ("update your app").
 */
export function Fleet() {
  return (
    <AdminPage title="Fleet">
      <Rollouts />
      <Versions />
      <Summary />
      <ListScope.Provider value="fleet">
        <Hosts />
      </ListScope.Provider>
    </AdminPage>
  );
}

function Rollouts() {
  const client = useQueryClient();
  const [acting, setActing] = useState<{ rollout: Rollout; action: "pause" | "widen" } | null>(null);
  const [step, setStep] = useState<string>("25");
  const rollouts = useQuery({
    queryKey: [ADMIN, "rollouts"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/rollouts")),
    refetchInterval: 30_000,
  });
  const rollout = acting?.rollout;
  return (
    <Section title="Rollouts of the Windows app">
      <QueryView
        query={rollouts}
        what="the rollouts"
        isEmpty={(list) => list.items.length === 0}
        empty={
          <Empty title="No release yet">
            A signed release starts here at 5% of hosts once the feed has it.
          </Empty>
        }
      >
        {(list) => (
          <Table
            caption="Rollouts"
            name="rollouts"
            columns={[
              "Release",
              "Hosts offered",
              "Its hosts",
              "Sessions lost, 24 h",
              "Reconnects a day",
              "Why",
              "",
            ]}
          >
            {list.items.map((item) => (
              <Row key={item.id}>
                <Cell className="tabular font-semibold">{item.id}</Cell>
                <Cell>
                  {item.paused ? (
                    <StatusChip size="sm" domain="flag" state="paused" />
                  ) : (
                    <Tag>{item.percent}%</Tag>
                  )}
                  {item.signedPercent !== null &&
                    item.signedPercent !== undefined &&
                    item.signedPercent < item.percent && (
                      <span className="block text-caption text-ink-subtle">
                        signed for {item.signedPercent}%
                      </span>
                    )}
                </Cell>
                <Cell className="tabular">
                  {item.hosts} <span className="text-ink-subtle">of {item.hosts + item.restHosts}</span>
                </Cell>
                <Cell className="tabular">
                  {Math.round(item.failureRate * 100)}%{" "}
                  <span className="text-ink-subtle">vs {Math.round(item.restFailureRate * 100)}%</span>
                </Cell>
                <Cell className="tabular">
                  {item.reconnectsPerHostDay}{" "}
                  <span className="text-ink-subtle">vs {item.restReconnectsPerHostDay}</span>
                </Cell>
                <Cell className="text-small">
                  {item.reason}
                  <span className="block text-caption text-ink-subtle">
                    <RelativeTime value={item.changedAt} />
                  </span>
                </Cell>
                <Cell>
                  <div className="flex flex-wrap gap-2">
                    {!item.paused && (
                      <ActionButton
                        data-testid="pause"
                        permission="rollouts.pause"
                        variant="secondary"
                        onClick={() => setActing({ rollout: item, action: "pause" })}
                      >
                        Pause
                      </ActionButton>
                    )}
                    {(item.paused || item.percent < 100) && (
                      <ActionButton
                        permission="rollouts.widen"
                        variant="secondary"
                        onClick={() => {
                          setStep(String(STEPS.find((each) => Number(each) > item.percent) ?? item.percent));
                          setActing({ rollout: item, action: "widen" });
                        }}
                        data-testid="widen"
                      >
                        {item.paused ? "Run again" : "Widen"}
                      </ActionButton>
                    )}
                  </div>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
      <ActionSheet
        open={acting !== null}
        onOpenChange={(open) => !open && setActing(null)}
        record={rollout}
        destructive={acting?.action === "pause"}
        title={acting?.action === "pause" ? `Pause ${rollout?.id ?? ""}?` : `Widen ${rollout?.id ?? ""}?`}
        change={
          acting?.action === "pause"
            ? "No host is offered it from now. Hosts that already updated keep it; the agent's own checks never change."
            : "More hosts are offered it, chosen by host id, so everyone offered it now still is. Another admin approves; with no one else to, it runs at once."
        }
        extra={
          acting?.action === "widen" ? (
            <SmallSelect
              label="Share of hosts"
              name="share"
              value={step}
              onChange={setStep}
              options={STEPS.filter((each) => Number(each) >= (rollout?.percent ?? 0)).map((each) => [
                each,
                `${each}%`,
              ])}
            />
          ) : null
        }
        confirm={acting?.action === "pause" ? "Pause now" : "Ask to widen"}
        onConfirm={async (reason) => {
          const id = acting!.rollout.id;
          if (acting!.action === "pause") {
            await adminData(
              adminApi.POST("/admin/v1/rollouts/{id}/pause", { params: { path: { id } }, body: { reason } }),
            );
          } else {
            await adminData(
              adminApi.POST("/admin/v1/rollouts/{id}/widen", {
                params: { path: { id } },
                body: { reason, percent: Number(step) },
              }),
            );
          }
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </Section>
  );
}

/** Where each version of the Windows app stands (ADR 0094), and the admin's marks on them. */
function Versions() {
  const [acting, setActing] = useState<{ version: Version; mark: Mark } | null>(null);
  const [message, setMessage] = useState("");
  const versions = useQuery({
    queryKey: [ADMIN, "agent-versions"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/agent-versions")),
    refetchInterval: 30_000,
  });
  const name = acting?.version.id ?? "";
  const act = (version: Version, mark: Mark) => {
    setMessage("");
    setActing({ version, mark });
  };
  const words = {
    blocked: {
      title: `Block ${name}?`,
      confirm: "Ask to block",
      change:
        "Laptops on it get no jobs, a job running on one stops and goes on elsewhere, and they connect only to update.",
    },
    must_update: {
      title: `Require an update from ${name}?`,
      confirm: "Ask to require",
      change: "Laptops on it finish a running job and get no new one until they have updated.",
    },
    none: {
      title: `Take the mark off ${name}?`,
      confirm: "Ask to unmark",
      change: "The releases decide again where it stands.",
    },
  }[acting?.mark ?? "none"];
  return (
    <Section title="Versions of the Windows app">
      <QueryView
        query={versions}
        what="the versions"
        isEmpty={(list) => list.items.length === 0}
        empty={<Empty title="No version yet">Releases, and the versions laptops run, show here.</Empty>}
      >
        {(list) => (
          <Table caption="Versions" name="versions" columns={["Version", "Stands", "Laptops", "Why", ""]}>
            {list.items.map((item) => (
              <Row key={item.id}>
                <Cell className="tabular font-semibold">{item.id}</Cell>
                <Cell>
                  <Tag>{STANDS[item.state] ?? item.state}</Tag>
                </Cell>
                <Cell className="tabular">{item.laptops}</Cell>
                <Cell className="text-small">
                  {item.mark !== "none" && (
                    <>
                      {item.hostMessage}
                      <span className="block text-caption text-ink-subtle">{item.reason}</span>
                    </>
                  )}
                </Cell>
                <Cell>
                  <div className="flex flex-wrap gap-2">
                    {item.mark !== "must_update" && item.mark !== "blocked" && (
                      <ActionButton
                        data-testid="require-update"
                        permission="versions.mark"
                        variant="secondary"
                        onClick={() => act(item, "must_update")}
                      >
                        Require update
                      </ActionButton>
                    )}
                    {item.mark !== "blocked" && (
                      <ActionButton
                        data-testid="block"
                        permission="versions.mark"
                        variant="secondary"
                        onClick={() => act(item, "blocked")}
                      >
                        Block
                      </ActionButton>
                    )}
                    {item.mark !== "none" && (
                      <ActionButton
                        data-testid="unmark"
                        permission="versions.mark"
                        variant="secondary"
                        onClick={() => act(item, "none")}
                      >
                        Unmark
                      </ActionButton>
                    )}
                  </div>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
      <ActionSheet
        open={acting !== null}
        onOpenChange={(open) => !open && setActing(null)}
        record={acting?.version}
        destructive={acting?.mark === "blocked"}
        title={words.title}
        change={`${words.change} Another admin approves; with no one else to, it runs at once.`}
        extra={
          acting && acting.mark !== "none" ? (
            <SmallField
              label="What its hosts are told"
              name="hostMessage"
              value={message}
              onChange={setMessage}
              width="w-full"
              required
            />
          ) : null
        }
        confirm={words.confirm}
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/agent-versions/{id}/mark", {
              params: { path: { id: acting!.version.id } },
              body: { mark: acting!.mark, hostMessage: message.trim(), reason },
            }),
          );
        }}
      />
    </Section>
  );
}

function Summary() {
  const summary = useQuery({
    queryKey: [ADMIN, "fleet-summary"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/fleet/summary")),
  });
  return (
    <Section title="The fleet at a glance">
      <QueryView query={summary} what="the fleet">
        {(fleet) => (
          <div className="flex flex-col gap-4">
            <StatGrid>
              <StatTile label="Hosts">{fleet.hosts}</StatTile>
              {fleet.latestRelease && (
                <StatTile label={`Behind ${fleet.latestRelease}`}>{fleet.stragglers}</StatTile>
              )}
              <StatTile label="Not seen for a day">{fleet.offlineDay}</StatTile>
              <StatTile label="Self-tests passed, 30 days">
                {fleet.selfTestPassRate == null ? "—" : `${Math.round(fleet.selfTestPassRate * 100)}%`}
              </StatTile>
            </StatGrid>
            <div className="grid grid-cols-1 gap-x-8 gap-y-6 *:min-w-0 md:grid-cols-2 2xl:grid-cols-3">
              <Counts
                caption="Agent versions"
                named="Agent version"
                counts={fleet.agentVersions}
                param="agentVersion"
              />
              <Counts
                caption="Distributions"
                named="Distro"
                counts={fleet.distroVersions}
                param="distroVersion"
              />
              <Counts caption="GPU models" named="GPU model" counts={fleet.gpuModels} param="gpuModel" />
              <Counts caption="Drivers" named="Driver" counts={fleet.driverVersions} param="driverVersion" />
              <Counts
                caption="Blocklists"
                named="Blocklist"
                counts={fleet.blocklistVersions}
                param="blocklistVersion"
              />
            </div>
          </div>
        )}
      </QueryView>
    </Section>
  );
}

/** One kind's counts, each value a link to the hosts that have it. */
function Counts({
  caption,
  named,
  counts,
  param,
}: {
  caption: string;
  /** What is counted, over its values. */
  named: string;
  counts: Count[];
  param: string;
}) {
  return (
    <Table caption={caption} name={param} columns={[named, "Hosts"]} plain>
      {counts.map((count) => (
        <Row key={count.value}>
          <Cell>
            <a
              href={`/admin/fleet/?${param}=${encodeURIComponent(count.value)}`}
              className="underline-offset-4 hover:underline"
            >
              {versionWords(count.value)}
            </a>
          </Cell>
          <Cell className="tabular">{count.hosts}</Cell>
        </Row>
      ))}
    </Table>
  );
}

type FleetFilter =
  "agentVersion" | "distroVersion" | "gpuModel" | "driverVersion" | "blocklistVersion" | "offline";

const FILTERS: Record<FleetFilter, string> = {
  agentVersion: "",
  distroVersion: "",
  gpuModel: "",
  driverVersion: "",
  blocklistVersion: "",
  offline: "",
};

function Hosts() {
  const client = useQueryClient();
  const [asked, setAsked] = useListParams({ ...FILTERS });
  const [draft, setDraft] = useDraft<Record<FleetFilter, string>>({ ...asked });
  const [notifying, setNotifying] = useState<string[] | null>(null);
  const [subject, setSubject] = useState("Please update the IdleO app");
  const view = useListView();
  const hosts = useInfiniteQuery({
    queryKey: [ADMIN, "fleet", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/fleet", {
          params: {
            query: {
              ...Object.fromEntries(Object.entries(asked).filter(([, value]) => value !== "")),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  const owners = [
    ...new Set((hosts.data?.pages ?? []).flatMap((page) => page.hosts.map((host) => host.ownerId))),
  ];
  return (
    <Section
      title="Hosts"
      action={
        <ActionButton
          permission="notices.publish"
          variant="secondary"
          onClick={() => setNotifying(owners)}
          disabled={owners.length === 0}
          why="No laptops match, so there's no one to notify."
        >
          Notify these owners
        </ActionButton>
      }
    >
      <div className="list-head">
        <FilterBar onSubmit={() => setAsked({ ...draft })}>
          <SmallField
            label="Agent version"
            value={draft.agentVersion}
            onChange={(value) => setDraft({ ...draft, agentVersion: value })}
            width="w-32"
          />
          <SmallField
            label="Distro"
            value={draft.distroVersion}
            onChange={(value) => setDraft({ ...draft, distroVersion: value })}
            width="w-32"
          />
          <SmallField
            label="GPU model"
            value={draft.gpuModel}
            onChange={(value) => setDraft({ ...draft, gpuModel: value })}
          />
          <SmallField
            label="Driver"
            value={draft.driverVersion}
            onChange={(value) => setDraft({ ...draft, driverVersion: value })}
            width="w-32"
          />
          <SmallField
            label="Blocklist"
            value={draft.blocklistVersion}
            onChange={(value) => setDraft({ ...draft, blocklistVersion: value })}
            width="w-56"
          />
          <SmallSelect
            label="Seen"
            value={draft.offline}
            onChange={(value) => setDraft({ ...draft, offline: value })}
            options={[
              ["", "Any time"],
              ["day", "Not for a day"],
            ]}
          />
        </FilterBar>
        <ListBar
          list="fleet"
          filters={{
            agentVersion: "agentVersion",
            distroVersion: "distroVersion",
            gpuModel: "gpuModel",
            driverVersion: "driverVersion",
            blocklistVersion: "blocklistVersion",
            offline: "offline",
          }}
        />
      </div>
      <PagedView
        query={hosts}
        what="hosts"
        items={(page) => page.hosts}
        empty={<Empty title="No hosts match" />}
      >
        {(rows) => (
          <Table
            caption="The fleet's hosts"
            list="fleet"
            sorts={{ Agent: "agentVersion", "Last seen": "lastSeenAt" }}
            columns={COLUMNS}
          >
            {rows.map((host) => (
              <Row key={host.id}>
                <Cell>
                  {host.name}
                  <span className="block">
                    <Id value={host.ownerId} page="user" label="owner" />
                  </span>
                </Cell>
                <Cell className="tabular">
                  {host.agentVersion ?? "—"}
                  {host.straggler && <span className="block text-caption text-danger">behind</span>}
                </Cell>
                <Cell className="tabular">{host.distroVersion ?? "—"}</Cell>
                <Cell>{host.gpuModel ?? "—"}</Cell>
                <Cell className="tabular">{host.driverVersion ?? "—"}</Cell>
                <Cell className="tabular">
                  {host.selfTestPassRate == null ? "—" : `${Math.round(host.selfTestPassRate * 100)}%`}
                </Cell>
                <Cell className="tabular">{host.reconnectsPerDay}</Cell>
                <Cell className="tabular text-small">{versionWords(host.blocklistVersion ?? "none")}</Cell>
                <Cell>{host.lastSeenAt ? <RelativeTime value={host.lastSeenAt} /> : "never"}</Cell>
                <Cell>
                  <RowLink href={`/admin/hosts/?id=${host.id}`}>
                    Open<span className="sr-only"> {host.name}</span>
                  </RowLink>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </PagedView>
      <ActionSheet
        open={notifying !== null}
        onOpenChange={(open) => !open && setNotifying(null)}
        title={`Notify ${notifying?.length ?? 0} owners?`}
        change="Emailed to the hosts listed. Over 20 needs another admin."
        extra={
          <SmallField label="Subject" name="subject" value={subject} onChange={setSubject} width="w-72" />
        }
        confirm="Send the notice"
        onConfirm={async (reason) => {
          if (subject.trim() === "") {
            throw new SheetProblem("Give the notice a subject.");
          }
          await adminData(
            adminApi.POST("/admin/v1/notices", {
              body: {
                userIds: notifying!,
                subject: subject.trim(),
                body: "A newer version of the IdleO app is ready for your laptop. Open the app and it updates when your laptop is idle; nothing else is needed.",
                reason,
              },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </Section>
  );
}
