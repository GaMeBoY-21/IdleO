import { useInfiniteQuery, useQuery, useQueryClient } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { useMemo, useState, type ReactNode } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { Link, useSearch } from "wouter";
import { buttonClasses } from "@/components/ui/Button";
import { RelativeTime } from "@/components/ui/Time";
import { formatMoney } from "@/lib/money";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminHost, type AdminScore, type AdminSelfTestStatus } from "./api";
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
  countOf,
  Facts,
} from "./ui";
import { ListAndRecord } from "./Split";
import { usePaletteActions } from "./Palette";
import { HostTabs } from "./Records";
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { useListParams, useListView, useDraft } from "./listView";

/** Hosts (ADR 0027): find them; one opens with its history, GPUs, certificates and telemetry, and what can be done. */
export function Hosts() {
  const id = new URLSearchParams(useSearch()).get("id");
  return (
    <ListAndRecord id={id} label="Host" list={<HostSearch />} record={(open) => <HostRecord id={open} />} />
  );
}

const STATUSES: [string, string][] = [
  ["", "Any"],
  ["pending", "Pending"],
  ["verified", "Verified"],
  ["active", "Active"],
  ["suspended", "Suspended"],
  ["removed", "Removed"],
];

function HostSearch() {
  const [asked, setAsked] = useListParams({ query: "", status: "" });
  const [query, setQuery] = useDraft(asked.query);
  const [status, setStatus] = useDraft(asked.status);
  const view = useListView();
  const hosts = useInfiniteQuery({
    queryKey: [ADMIN, "hosts", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/hosts", {
          params: {
            query: {
              ...(asked.query ? { query: asked.query } : {}),
              ...(asked.status ? { status: asked.status } : {}),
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
    <AdminPage title="Hosts" count={countOf(hosts, (page) => page.hosts)}>
      <div className="list-head">
        <FilterBar onSubmit={() => setAsked({ query: query.trim(), status })}>
          <SmallField
            label="Name, host id or owner id"
            name="query"
            value={query}
            onChange={setQuery}
            width="w-72"
          />
          <SmallSelect label="Status" value={status} onChange={setStatus} options={STATUSES} />
        </FilterBar>
        <ListBar list="hosts" filters={{ query: "query", status: "status" }} />
      </div>
      <PagedView
        query={hosts}
        what="hosts"
        items={(page) => page.hosts}
        empty={<Empty title="No hosts match">Try part of a name, or a whole host or owner id.</Empty>}
      >
        {(rows) => (
          <Table
            caption="Hosts"
            list="hosts"
            sorts={{ Name: "name", Status: "status" }}
            columns={["Name", "Status", "Agent", "GPUs", "Owner", "Last seen", ""]}
          >
            {rows.map((host) => (
              <Row key={host.id}>
                <Cell>{host.name}</Cell>
                <Cell>
                  <HostStatus status={host.status} />
                </Cell>
                <Cell>
                  {host.online ? (
                    <StatusChip size="sm" domain="presence" state="online" />
                  ) : host.presence === "UNKNOWN" ? (
                    <StatusChip size="sm" domain="presence" state="unknown" />
                  ) : (
                    <StatusChip size="sm" domain="presence" state="offline" />
                  )}
                </Cell>
                <Cell>{host.gpuModels.join(", ") || "—"}</Cell>
                <Cell>
                  <Id value={host.ownerId} page="user" />
                </Cell>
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
    </AdminPage>
  );
}

/** The host score in numbers (the control plane's hosts module): what the scheduler ranks it by, and what it is made of. */
function HostScore({ score }: { score: AdminScore | null }) {
  return (
    <Section title="Host score" testId="host-score">
      {score === null ? (
        <Empty title="No score yet">Worked out nightly and after each session. New hosts count as 0.5.</Empty>
      ) : (
        <Facts
          items={[
            ["Reliability", `${score.reliability.toFixed(3)} (${score.label})`],
            [
              "Bandwidth",
              `${score.bandwidth.toFixed(3)}${score.speedKbps ? `, ${Math.round(score.speedKbps / 1000)} Mbit/s` : ", not measured"}`,
            ],
            [
              "Sessions, 30 days",
              `${score.sessionsFinished} finished, ${score.sessionsLost} lost to the host`,
            ],
            ["Session score", score.sessionScore.toFixed(3)],
            ["Self-tests, 30 days", `${score.selfTestsPassed} passed, ${score.selfTestsFailed} failed`],
            ["Self-test score", score.selfTestScore.toFixed(3)],
            ["Rating score, 90 days", score.ratingScore.toFixed(3)],
            ["Upheld reports", String(score.reportsUpheld)],
            ["Admin flags", String(score.flags)],
            ["Taken off", score.penalty.toFixed(3)],
            ["Worked out", <RelativeTime key="at" value={score.computedAt} />],
          ]}
        />
      )}
    </Section>
  );
}

/** The newest self-test run from the web app, each check as it arrived. */
function SelfTestRun({ status }: { status: AdminSelfTestStatus | null }) {
  const run = status?.run;
  if (!run) {
    return null;
  }
  const words: Record<string, string> = {
    running: "running",
    passed: "passed",
    failed: "a check failed",
    refused: `the app wouldn't run it (${run.refused ?? "refused"})`,
    timed_out: "the app didn't answer in time",
  };
  return (
    <Section title="Self-test asked for here">
      <Table
        name="self-test-run"
        caption={`Asked for ${run.byAdmin ? "by an admin" : "by its owner"}: ${words[run.state] ?? run.state}`}
        columns={["Check", "Result", "What it found", "Took"]}
      >
        {run.checks.map((check) => (
          <Row key={check.name}>
            <Cell>{word(check.name)}</Cell>
            <Cell>{check.passed ? "passed" : "failed"}</Cell>
            <Cell>{check.detail}</Cell>
            <Cell className="tabular">{check.tookMs} ms</Cell>
          </Row>
        ))}
      </Table>
    </Section>
  );
}

function HostStatus({ status }: { status: string }) {
  return <StatusChip size="sm" domain="account" state={status} />;
}

const NOT_REPORTED = "Not reported";

const gigabytes = (mb: number | null | undefined) =>
  mb == null ? NOT_REPORTED : `${Math.round(mb / 1024)} GB`;

/** What a full self-test measured (ADR 0087): billions of 32-bit calculations a second, and whether renters see it. */
function GpuSpeed({ speed }: { speed: AdminHost["gpus"][number]["speed"] }) {
  if (speed == null) {
    return <>Not measured yet</>;
  }
  const states: Record<string, string> = {
    held: `held, not shown: ${speed.why ?? "unlikely for this GPU"}`,
    hidden: "hidden by an admin",
  };
  return (
    <>
      <span className="tabular">{speed.gflops.toLocaleString("en-IN")} GFLOPS</span>,{" "}
      <RelativeTime value={speed.measuredAt} />
      {speed.state in states ? ` (${states[speed.state]})` : null}
    </>
  );
}

/** Why a laptop isn't open to renters though nobody suspended it (ADR 0093). */
const CHECKS: Record<NonNullable<AdminHost["check"]>["state"], string> = {
  checking: "approved, and opens to renters by itself once our test job passes on it",
  stopped: "failed: no new jobs and its earnings held, until its review in Abuse is decided",
};

type Action = "activate" | "suspend" | "revoke-certificates" | "run-self-test" | "show-speed" | "hide-speed";

/** How an update offered to the host ended, in words. */
const UPDATE_OUTCOMES: Record<string, string> = {
  installed: "installed",
  rolled_back: "rolled back",
  failed_verify: "didn't match the release",
  failed_download: "couldn't be downloaded",
};

const ACTIONS: Record<
  Action,
  { title: string; confirm: string; change: (host: AdminHost) => string; destructive: boolean }
> = {
  activate: {
    title: "Activate",
    confirm: "Activate",
    change: (host) =>
      `${host.name} goes from ${host.status} to active and can be offered sessions. Refused unless its agent has a valid certificate, a listing and a reported GPU. While our test jobs are on, a new laptop runs one first and then opens by itself; activating it again opens it without one.`,
    destructive: false,
  },
  suspend: {
    title: "Suspend",
    confirm: "Suspend",
    change: (host) =>
      `${host.name} goes from ${host.status} to suspended: no new sessions, and its agent is refused at its next connection.`,
    destructive: true,
  },
  "run-self-test": {
    title: "Run a self-test on",
    confirm: "Run self-test",
    change: (host) =>
      `${host.name}'s app runs its full self-test now and sends each check as it ends. It takes a minute or two; it can't run while a session does, and a machine gets 6 a day.`,
    destructive: false,
  },
  "show-speed": {
    title: "Show the GPU speed of",
    confirm: "Show it",
    change: (host) =>
      `Renters see the speed ${host.name} measured, in the list of GPUs. It was held because it's unlikely for that GPU.`,
    destructive: false,
  },
  "hide-speed": {
    title: "Hide the GPU speed of",
    confirm: "Hide it",
    change: (host) =>
      `Renters see "Not measured yet" for ${host.name} until its next full self-test measures it again.`,
    destructive: false,
  },
  "revoke-certificates": {
    title: "Revoke the certificates of",
    confirm: "Revoke certificates",
    change: (host) =>
      `Every certificate ${host.name} still has (${host.certificates.filter((certificate) => certificate.revokedAt === null).length}) is revoked and its agent is cut off. Its owner must enrol it again with a new code.`,
    destructive: true,
  },
};

function HostRecord({ id }: { id: string }) {
  const client = useQueryClient();
  const host = useQuery({
    ...RECORDS.host(id),
    refetchInterval: 15_000,
  });
  const selfTest = useQuery({
    queryKey: [ADMIN, "host", id, "self-test"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/hosts/{id}/self-test", { params: { path: { id } } })),
    refetchInterval: (query) => (query.state.data?.run?.state === "running" ? 2_000 : false),
  });
  const [action, setAction] = useState<Action | null>(null);
  const status = host.data?.status;
  usePaletteActions(
    useMemo(
      () =>
        status === undefined || status === "removed"
          ? []
          : [
              ...(status === "active"
                ? []
                : [
                    {
                      label: "Activate this host…",
                      permission: "hosts.activate",
                      run: () => setAction("activate"),
                    },
                  ]),
              ...(status === "suspended"
                ? []
                : [
                    {
                      label: "Suspend this host…",
                      permission: "hosts.suspend",
                      run: () => setAction("suspend"),
                    },
                  ]),
            ],
      [status],
    ),
  );
  return (
    <AdminPage
      title="Host"
      name={host.data?.name ?? null}
      trail={[{ label: "Hosts", href: "/admin/hosts/" }]}
    >
      <QueryView query={host} what="this host">
        {(found) => (
          <>
            <Facts
              items={[
                ["Name", found.name],
                ["Status", <HostStatus key="status" status={found.status} />],
                ...(found.check
                  ? [
                      [
                        "Test job",
                        <span key="check" data-testid="host-check">
                          {CHECKS[found.check.state]},{" "}
                          <RelativeTime value={found.check.since} prefix="since" />
                        </span>,
                      ] as [string, ReactNode],
                    ]
                  : []),
                [
                  "Agent",
                  found.online ? (
                    <span key="agent">
                      online
                      {found.connectedSince ? (
                        <RelativeTime value={found.connectedSince} prefix=", connected" />
                      ) : null}
                      {found.agentVersion ? `, version ${found.agentVersion}` : ""}
                    </span>
                  ) : (
                    `${found.presence === "UNKNOWN" ? "status unknown, checking…" : "offline"}${
                      found.agentVersion ? `, version ${found.agentVersion}` : ""
                    }`
                  ),
                ],
                ["Host id", <Id key="id" value={found.id} />],
                ["Owner", <Id key="owner" value={found.ownerId} page="user" />],
                [
                  "Price",
                  found.pricePerHour == null
                    ? "no listing"
                    : `${formatMoney(found.pricePerHour, found.currency ?? undefined)} an hour`,
                ],
                ["Disk kept free", `${found.keepFreeGb} GB`],
                ["Agent version", found.agentVersion ?? "hasn't connected yet"],
                [
                  "Last update",
                  found.lastUpdate
                    ? `${found.lastUpdate.version}: ${UPDATE_OUTCOMES[found.lastUpdate.outcome] ?? found.lastUpdate.outcome}${found.lastUpdate.detail ? ` (${found.lastUpdate.detail})` : ""}`
                    : "none offered yet",
                ],
                [
                  "Paused",
                  found.pausedAt ? (
                    found.pausedUntil ? (
                      <RelativeTime key="paused" value={found.pausedUntil} prefix="until" />
                    ) : (
                      "until its owner resumes"
                    )
                  ) : (
                    "no"
                  ),
                ],
                ["Added", <RelativeTime key="created" value={found.createdAt} />],
              ]}
            />
            <div className="flex flex-wrap gap-2">
              <ActionButton
                data-testid="activate"
                permission="hosts.activate"
                variant="secondary"
                onClick={() => setAction("activate")}
                disabled={found.status === "active" || found.status === "removed"}
                why={found.status === "active" ? "It's active already." : "It was removed."}
              >
                Activate
              </ActionButton>
              <ActionButton
                data-testid="suspend"
                permission="hosts.suspend"
                variant="secondary"
                onClick={() => setAction("suspend")}
                disabled={found.status === "suspended" || found.status === "removed"}
                why={found.status === "suspended" ? "It's suspended already." : "It was removed."}
              >
                Suspend
              </ActionButton>
              <ActionButton
                data-testid="revoke"
                permission="hosts.certificates.revoke"
                variant="secondary"
                onClick={() => setAction("revoke-certificates")}
                disabled={found.certificates.every((certificate) => certificate.revokedAt !== null)}
                why="Every certificate it has is revoked already."
              >
                Revoke certificates
              </ActionButton>
              <ActionButton
                data-testid="run-self-test"
                permission="hosts.self-test"
                variant="secondary"
                onClick={() => setAction("run-self-test")}
                disabled={!selfTest.data?.canRun}
              >
                Run self-test
              </ActionButton>
              <Link href={`/admin/sessions/?host=${found.id}`} className={buttonClasses("secondary")}>
                Sessions it ran
              </Link>
            </div>
            {selfTest.data && !selfTest.data.canRun && selfTest.data.whyNot ? (
              <p className="text-small text-ink-subtle">{selfTest.data.whyNot.message}</p>
            ) : null}
            <HostScore score={found.score ?? null} />
            <SelfTestRun status={selfTest.data ?? null} />
            <Section title="Self-test">
              {found.selfTest ? (
                <Table
                  name="self-test"
                  caption={`Self-test ${found.selfTest.passed ? "passed" : "failed"}, agent ${found.selfTest.agentVersion ?? "—"}, distro ${found.selfTest.distroVersion || "—"}`}
                  columns={["Check", "Result", "What it found", "Took"]}
                >
                  {found.selfTest.checks.map((check) => (
                    <Row key={check.name}>
                      <Cell>{word(check.name)}</Cell>
                      <Cell>{check.passed ? "passed" : "failed"}</Cell>
                      <Cell>{check.detail}</Cell>
                      <Cell className="tabular">{check.tookMs} ms</Cell>
                    </Row>
                  ))}
                </Table>
              ) : (
                <Empty title="No self-test yet">
                  Its agent runs one after it links, and after each update.
                </Empty>
              )}
            </Section>
            {action !== null && (
              <ActionSheet
                open
                onOpenChange={(next) => !next && setAction(null)}
                record={found}
                typed={ACTIONS[action].destructive ? found.name : undefined}
                title={`${ACTIONS[action].title} ${found.name}?`}
                change={ACTIONS[action].change(found)}
                confirm={ACTIONS[action].confirm}
                destructive={ACTIONS[action].destructive}
                onConfirm={async (reason) => {
                  if (action === "show-speed" || action === "hide-speed") {
                    await adminData(
                      adminApi.POST("/admin/v1/hosts/{id}/gpu-speed", {
                        params: { path: { id } },
                        body: { show: action === "show-speed", reason },
                      }),
                    );
                    await client.invalidateQueries({ queryKey: [ADMIN] });
                    return;
                  }
                  const path =
                    action === "activate"
                      ? "/admin/v1/hosts/{id}/activate"
                      : action === "suspend"
                        ? "/admin/v1/hosts/{id}/suspend"
                        : action === "run-self-test"
                          ? "/admin/v1/hosts/{id}/self-tests"
                          : "/admin/v1/hosts/{id}/revoke-certificates";
                  await adminData(adminApi.POST(path, { params: { path: { id } }, body: { reason } }));
                  await client.invalidateQueries({ queryKey: [ADMIN] });
                }}
              />
            )}
            <Section title="Telemetry">
              {found.telemetry.now ? (
                <Table
                  caption="GPUs now"
                  name="gpus-now"
                  columns={["GPU", "Temperature", "Use", "Memory used"]}
                >
                  {found.telemetry.now.gpus.map((gpu) => (
                    <Row key={gpu.gpuUuid}>
                      <Cell className="tabular">{gpu.gpuUuid}</Cell>
                      <Cell className="tabular">{gpu.tempC} °C</Cell>
                      <Cell className="tabular">{gpu.utilPct}%</Cell>
                      <Cell className="tabular">{gpu.vramUsedMb} MB</Cell>
                    </Row>
                  ))}
                </Table>
              ) : (
                <Empty title="No reading now">
                  Its agent isn&apos;t connected, so there&apos;s no heartbeat to show.
                </Empty>
              )}
            </Section>
            <Section title="GPUs">
              {found.gpus.length === 0 ? (
                <Empty title="No GPU reported" />
              ) : (
                <Table
                  caption="GPUs"
                  name="gpus"
                  columns={["Model", "Memory", "Driver", "Speed", "First seen", "Gone"]}
                >
                  {found.gpus.map((gpu) => (
                    <Row key={gpu.uuid}>
                      <Cell>{gpu.model}</Cell>
                      <Cell className="tabular">{Math.round(gpu.vramMb / 1024)} GB</Cell>
                      <Cell>{gpu.driverVersion ?? "—"}</Cell>
                      <Cell>
                        <GpuSpeed speed={gpu.speed ?? null} />
                      </Cell>
                      <Cell>
                        <RelativeTime value={gpu.firstSeenAt} />
                      </Cell>
                      <Cell>{gpu.goneAt ? <RelativeTime value={gpu.goneAt} /> : "—"}</Cell>
                    </Row>
                  ))}
                </Table>
              )}
              {found.gpus.some((gpu) => gpu.speed?.state === "held") && (
                <div className="mt-4 flex flex-wrap gap-2">
                  <ActionButton
                    data-testid="show-speed"
                    permission="hosts.activate"
                    variant="secondary"
                    onClick={() => setAction("show-speed")}
                  >
                    Show its speed to renters
                  </ActionButton>
                  <ActionButton
                    data-testid="hide-speed"
                    permission="hosts.activate"
                    variant="secondary"
                    onClick={() => setAction("hide-speed")}
                  >
                    Keep it hidden
                  </ActionButton>
                </div>
              )}
            </Section>
            <Section title="Computer">
              {found.machine ? (
                <Facts
                  items={[
                    ["Processor", found.machine.cpu ?? NOT_REPORTED],
                    ["Processor cores", found.machine.cpuCores ?? NOT_REPORTED],
                    ["Memory", gigabytes(found.machine.memoryMb)],
                    ["Memory one job may use", gigabytes(found.machine.jobMemoryMb)],
                    ["Disk", gigabytes(found.machine.diskMb)],
                    ["Reported", <RelativeTime key="reported" value={found.machine.reportedAt} />],
                  ]}
                />
              ) : (
                <Empty title="Not reported">
                  Its app is older than 0.2.0, or hasn&apos;t connected since.
                </Empty>
              )}
            </Section>
            <Section title="Certificates">
              {found.certificates.length === 0 ? (
                <Empty title="No certificates" />
              ) : (
                <Table
                  caption="Certificates"
                  name="certificates"
                  columns={["Serial", "Issued", "Expires", "Revoked"]}
                >
                  {found.certificates.map((certificate) => (
                    <Row key={certificate.serial}>
                      <Cell className="tabular">{certificate.serial.slice(-12)}</Cell>
                      <Cell>
                        <RelativeTime value={certificate.createdAt} />
                      </Cell>
                      <Cell>
                        <RelativeTime value={certificate.notAfter} />
                      </Cell>
                      <Cell>
                        {certificate.revokedAt ? <RelativeTime value={certificate.revokedAt} /> : "—"}
                      </Cell>
                    </Row>
                  ))}
                </Table>
              )}
            </Section>
            <Section title="Status history">
              {found.statusHistory.length === 0 ? (
                <Empty title="No changes yet" />
              ) : (
                <Table
                  caption="Status history"
                  name="status-history"
                  columns={["Change", "Why", "By", "When"]}
                >
                  {found.statusHistory.map((change) => (
                    <Row key={`${change.at}-${change.to}`}>
                      <Cell>
                        {change.from} → {change.to}
                      </Cell>
                      <Cell>{change.reason}</Cell>
                      <Cell>{change.changedBy}</Cell>
                      <Cell>
                        <RelativeTime value={change.at} />
                      </Cell>
                    </Row>
                  ))}
                </Table>
              )}
            </Section>
            {/* Under the record once it's in, so it doesn't sit under the loading one and then jump down. */}
            <HostTabs id={id} />
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}
