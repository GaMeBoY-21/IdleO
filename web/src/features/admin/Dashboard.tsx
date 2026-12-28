import { hourHere } from "@/lib/time";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Heatmap } from "./HeatGrid";
import { lazy, Suspense, useEffect, useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { Link } from "wouter";
import { readEvents } from "@/api/stream";
import { config } from "@/config";
import { useNow } from "@/lib/clock";
import { formatMoney } from "@/lib/money";
import { Skeleton } from "@/components/ui/Skeleton";
import { RelativeTime } from "@/components/ui/Time";
import { useCan } from "./permissions";
import { ADMIN, adminApi, adminData, type Schemas } from "./api";
import { word } from "./words";
import { AdminPage, Cell, Empty, QueryView, Row, Section, SmallSelect, Table, TableSkeleton } from "./ui";

// The funnels' tabs are far down the control room: they load after it has painted, not with it.
const RecordTabs = lazy(() => import("./RecordTabs").then((m) => ({ default: m.RecordTabs })));
// So are the installs, at its foot.
const Installs = lazy(() => import("./Installs").then((m) => ({ default: m.Installs })));
import { ListScope, useListParam } from "./listView";
import { useApprovalsWaiting, useQueueCounts } from "./queueCounts";
import { cn } from "@/lib/cn";

type ControlRoom = Schemas["ControlRoomDashboard"];
type DemandCell = Schemas["ControlRoomDemand"];
type CohortStep = Schemas["ControlRoomCohortStep"];

/** Each part's age past which the page says it's stale: two missed rollups. */
const STALE_MS = { health: 30_000, other: 150_000 };

/**
 * The control room (ADR 0056): the marketplace, supply and demand, the funnels, the control plane's own health and, for
 * an admin who can read money, money; all from the rollups, sent every 10 seconds over the dashboard's stream. It asks
 * again itself only while that stream is down. Every figure opens the list behind it.
 */
export function Dashboard() {
  const can = useCan();
  const client = useQueryClient();
  const [streamDown, setStreamDown] = useState(false);
  const room = useQuery({
    queryKey: [ADMIN, "control-room"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/control-room")),
    // The stream keeps it fresh; only after it's been lost does this.
    refetchInterval: streamDown ? 10_000 : false,
    enabled: can("ops.dashboard.read"),
  });
  useEffect(() => {
    if (!can("ops.dashboard.read")) {
      return;
    }
    const stop = new AbortController();
    void (async () => {
      while (!stop.signal.aborted) {
        try {
          const { response } = await adminApi.GET("/admin/v1/control-room/stream", {
            parseAs: "stream",
            signal: stop.signal,
          });
          if (!response.ok) {
            setStreamDown(true);
            break;
          }
          await readEvents(response, (event) => {
            if (event.event === "dashboard") {
              setStreamDown(false);
              client.setQueryData([ADMIN, "control-room"], JSON.parse(event.data) as ControlRoom);
            }
          });
        } catch {
          // Closed, or the network blinked: polling covers it until the stream is back.
          setStreamDown(true);
        }
        await new Promise((resolve) => setTimeout(resolve, 1_000));
      }
    })();
    return () => stop.abort();
  }, [can, client]);
  return (
    <AdminPage title="Control room">
      {can("ops.dashboard.read") && (
        <QueryView
          query={room}
          what="the control room"
          skeleton={
            <div
              role="status"
              aria-label="Loading the control room"
              data-testid="loading"
              className="grid grid-cols-1 gap-2 xl:grid-cols-2"
            >
              {["money", "marketplace", "supply", "funnels"].map((part) => (
                <Skeleton key={part} className="h-56 w-full" />
              ))}
            </div>
          }
        >
          {(figures) => <Panels figures={figures} />}
        </QueryView>
      )}
      {can("hosts.read") && (
        <ListScope.Provider value="installs">
          <Suspense fallback={<Skeleton className="h-40 w-full" />}>
            <Installs />
          </Suspense>
        </ListScope.Provider>
      )}
    </AdminPage>
  );
}

/** One currency's money: two are never added together (ADR 0066). */
function MoneyWindows({
  currency,
  windows,
}: {
  currency: string;
  windows: Pick<NonNullable<ControlRoom["money"]>, "today" | "week" | "month" | "hostsUnpaidPaise">;
}) {
  return (
    <>
      <Table
        caption={`Money${currency === "INR" ? "" : ` in ${currency}`}, tied to the ledger`}
        name={`money-${currency}`}
        columns={["", "Today", "7 days", "30 days"]}
        plain
      >
        {(
          [
            ["GMV", "gmvPaise", "/admin/money-reports/"],
            ["Take", "takePaise", "/admin/money-reports/"],
            ["Refunds", "refundsPaise", "/admin/refunds/"],
            ["Chargebacks", "chargebacksPaise", "/admin/chargebacks/"],
          ] as const
        ).map(([label, key, href]) => (
          <Row key={key}>
            <Cell>
              <Link href={href} className="font-medium underline-offset-4 hover:underline">
                {label}
              </Link>
            </Cell>
            {(["today", "week", "month"] as const).map((window) => (
              <Cell key={window} className="tabular">
                {formatMoney(windows[window][key], currency)}
              </Cell>
            ))}
          </Row>
        ))}
      </Table>
      {windows.hostsUnpaidPaise != null && (
        <p className="text-small">
          <Link
            href="/admin/payouts/"
            className="inline-flex items-center font-medium underline-offset-4 hover:underline pointer-coarse:min-h-touch"
          >
            Hosts&apos; earnings not paid yet
          </Link>
          : <span className="tabular">{formatMoney(windows.hostsUnpaidPaise, currency)}</span>
        </p>
      )}
    </>
  );
}

function Panels({ figures }: { figures: ControlRoom }) {
  const now = useNow("half-minute");
  const market = figures.marketplace;
  const supply = figures.supply;
  const stale = (part: string) => {
    const at = figures.computedAt[part];
    return at === undefined || now - Date.parse(at) > (part === "health" ? STALE_MS.health : STALE_MS.other);
  };
  return (
    <div className="flex flex-col gap-6">
      <Strip figures={figures} />
      <div className="grid grid-cols-1 gap-6 *:min-w-0 xl:grid-cols-2">
        {figures.money && (
          <Panel title="Money" at={figures.computedAt.money} stale={stale("money")}>
            <MoneyWindows currency="INR" windows={figures.money} />
            {(figures.money.elsewhere ?? []).map((part) => (
              <MoneyWindows key={part.currency} currency={part.currency} windows={part} />
            ))}
          </Panel>
        )}
        {market && (
          <Panel title="Marketplace" at={figures.computedAt.marketplace} stale={stale("marketplace")}>
            {market.bookingsLastDay === 0 && market.bookingsWaiting === 0 && market.sessionsRunning === 0 ? (
              // Nothing booked: one line, not a row of tiles that each say "—".
              <Empty title="No sessions in the last 24 hours" />
            ) : (
              <ul aria-label="The marketplace now" className="figures figures-two">
                <Figure
                  label="Waiting to match"
                  value={market.bookingsWaiting}
                  href="/admin/sessions/?state=REQUESTED"
                />
                <Figure label="Booked in 24 h" value={market.bookingsLastDay} href="/admin/sessions/" />
                <Figure
                  label="Time to match"
                  value={market.matchP50Seconds == null ? "—" : `${market.matchP50Seconds} s`}
                  means={
                    market.matchP95Seconds == null ? "none matched today" : `p95 ${market.matchP95Seconds} s`
                  }
                  href="/admin/sessions/"
                />
                <Figure
                  label="Starts that ran"
                  value={
                    market.startsAttempted === 0
                      ? "—"
                      : `${Math.round((100 * market.startsSucceeded) / market.startsAttempted)}%`
                  }
                  means={`${market.startsSucceeded} of ${market.startsAttempted} in 24 h`}
                  href="/admin/sessions/"
                />
              </ul>
            )}
            {market.failures.length > 0 && (
              <Table
                caption="Why sessions failed, last 24 hours"
                name="failure-reasons"
                columns={["Reason", "How many"]}
                plain
              >
                {market.failures.map((failure) => (
                  <Row key={failure.reason}>
                    <Cell>
                      <Link
                        href="/admin/sessions/?state=FAILED"
                        className="underline-offset-4 hover:underline"
                      >
                        {word(failure.reason)}
                      </Link>
                    </Cell>
                    <Cell className="tabular">{failure.count}</Cell>
                  </Row>
                ))}
              </Table>
            )}
          </Panel>
        )}
      </div>
      {supply && (
        <Panel title="Supply and demand" at={figures.computedAt.supply} stale={stale("supply")}>
          {models(supply).length === 0 ? (
            <Empty title="No hosts online in the last 24 hours" />
          ) : (
            <Table
              caption="Hosts by GPU model"
              name="gpu-models"
              columns={["GPU model", "Online now", "Online GPU-hours, 24 h", "Utilisation"]}
              plain
            >
              {models(supply).map((model) => (
                <Row key={model}>
                  <Cell>
                    <Link
                      href={`/admin/hosts/?query=${encodeURIComponent(model)}`}
                      className="underline-offset-4 hover:underline"
                    >
                      {model}
                    </Link>
                  </Cell>
                  <Cell className="tabular">
                    {supply.online == null
                      ? "Unknown"
                      : (supply.online.find((row) => row.model === model)?.value ?? 0)}
                  </Cell>
                  <Cell className="tabular">
                    {supply.onlineGpuHours.find((row) => row.model === model)?.value ?? 0}
                  </Cell>
                  <Cell className="tabular">
                    {(() => {
                      const ratio = figures.utilisation.find((row) => row.model === model)?.value;
                      return ratio === undefined ? "—" : `${Math.round(ratio * 100)}%`;
                    })()}
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
          <div className="grid grid-cols-1 gap-6 *:min-w-0 xl:grid-cols-2">
            <Heatmap
              caption="Demand: session-hours by hour of your day, last 7 days"
              name="demand-hours"
              cells={market?.demand ?? []}
              empty="No sessions in the last 7 days"
            />
            <Heatmap
              caption="Supply: hosts online by hour of your day, last 7 days"
              name="supply-hours"
              cells={supply.supply}
              empty="No hosts online in the last 7 days"
            />
          </div>
        </Panel>
      )}
      <Panel title="Demand asked, served and missed" at={figures.computedAt.demand} stale={stale("demand")}>
        <Demand cells={figures.demand} />
      </Panel>
      {/* Side by side only where the cohorts' seven columns fit without scrolling. */}
      <div className="grid grid-cols-1 gap-6 *:min-w-0 2xl:grid-cols-2">
        <Panel title="Funnels" at={figures.computedAt.funnels} stale={stale("funnels")}>
          <Suspense fallback={<TableSkeleton what="the funnels" />}>
            <RecordTabs
              label="How the funnels are counted"
              tabs={[
                {
                  id: "cohorts",
                  label: "By sign-up week",
                  needs: "",
                  render: () => <Cohorts rows={figures.cohorts} />,
                },
                {
                  id: "all-time",
                  label: "All time",
                  needs: "",
                  render: () => <AllTime steps={figures.funnels} />,
                },
              ]}
            />
          </Suspense>
        </Panel>
        <Panel title="Health" at={figures.computedAt.health} stale={stale("health")}>
          {figures.health.length === 0 && <Empty title="No check has reported yet" />}
          <ul
            aria-label="The control plane's checks"
            data-testid="checks"
            className="grid grid-cols-1 gap-x-6 gap-y-2 md:grid-cols-2"
          >
            {figures.health.map((check) => (
              <li key={check.name} className="flex items-start gap-2 text-small">
                <span className="flex min-h-7 min-w-20 shrink-0 items-center">
                  <StatusChip size="sm" domain="health" state={check.ok ? "ok" : "look"} />
                </span>
                <span className="min-w-0 wrap-anywhere">
                  {HEALTH_LINKS[check.name] !== undefined ? (
                    <Link
                      href={HEALTH_LINKS[check.name] ?? "/admin/"}
                      className="inline-flex min-h-7 items-center font-medium underline-offset-4 hover:underline"
                    >
                      {check.name}
                    </Link>
                  ) : (
                    <span className="inline-flex min-h-7 items-center font-medium">{check.name}</span>
                  )}
                  <span className="block text-caption text-ink-subtle">{check.detail}</span>
                </span>
              </li>
            ))}
          </ul>
          <p className="text-caption text-ink-subtle">
            {config.grafanaUrl ? (
              <a
                href={`${config.grafanaUrl}/alerting/list`}
                className="inline-flex min-h-6 items-center underline underline-offset-4"
              >
                Alerts in Grafana
              </a>
            ) : (
              "Alerts: Grafana Cloud"
            )}
          </p>
        </Panel>
      </div>
    </div>
  );
}

/** The funnels over everyone there's ever been: each step's people, and their share of the step before. */
function AllTime({ steps }: { steps: Schemas["ControlRoomStep"][] }) {
  return (
    <div className="flex flex-col gap-4">
      {(["renters", "hosts"] as const).map((funnel) => (
        <Table
          key={funnel}
          caption={funnel === "renters" ? "Renters, all time" : "Hosts, all time"}
          name={`${funnel}-totals`}
          columns={["Step", "People", "Of the step before"]}
          plain
        >
          {steps
            .filter((step) => step.funnel === funnel)
            .map((step, index, all) => (
              <Row key={step.step}>
                <Cell>
                  <Link
                    href={funnel === "renters" ? "/admin/users/" : "/admin/hosts/"}
                    className="underline-offset-4 hover:underline"
                  >
                    {step.step}
                  </Link>
                </Cell>
                <Cell className="tabular">{step.people}</Cell>
                <Cell className="tabular">
                  {share(step.people, index === 0 ? undefined : all[index - 1]?.people)}
                </Cell>
              </Row>
            ))}
        </Table>
      ))}
    </div>
  );
}

/** One step's figure for a week: its share of everyone who signed up then, and whether that can still grow. */
function within(count: number, signedUp: number, whole: boolean): string {
  const shown = signedUp === 0 ? "—" : `${Math.round((100 * count) / signedUp)}% (${count})`;
  return whole ? shown : `${shown}, so far`;
}

/**
 * The funnels by sign-up week: everyone who joined that week, and how many of them reached each step within 7 and 30
 * days of joining. A week still inside its window says "so far", since its figure can still grow.
 */
function Cohorts({ rows }: { rows: CohortStep[] }) {
  if (rows.length === 0) {
    return <Empty title="No sign-ups in the last 12 weeks" />;
  }
  return (
    <div className="flex flex-col gap-4">
      {(["renters", "hosts"] as const).map((funnel) => {
        const mine = rows.filter((row) => row.funnel === funnel);
        const steps = [...new Map(mine.map((row) => [row.order, row.step])).entries()].sort(
          ([one], [other]) => one - other,
        );
        const weeks = [...new Set(mine.map((row) => row.week))].sort().reverse();
        return (
          <Table
            key={funnel}
            caption={funnel === "renters" ? "Renters by sign-up week" : "Hosts by sign-up week"}
            name={`${funnel}-weeks`}
            plain
            columns={[
              "Week of",
              "Signed up",
              ...steps.flatMap(([, step]) => [`${step}, 7 days`, `${step}, 30 days`]),
            ]}
          >
            {weeks.map((week) => {
              const inWeek = mine.filter((row) => row.week === week);
              return (
                <Row key={week}>
                  <Cell className="tabular whitespace-nowrap">{week}</Cell>
                  <Cell className="tabular">{inWeek[0]?.signedUp ?? 0}</Cell>
                  {steps.flatMap(([order]) => {
                    const row = inWeek.find((each) => each.order === order);
                    return [
                      <Cell key={`${order}-7`} className="tabular whitespace-nowrap">
                        {row ? within(row.within7, row.signedUp, row.whole7) : "—"}
                      </Cell>,
                      <Cell key={`${order}-30`} className="tabular whitespace-nowrap">
                        {row ? within(row.within30, row.signedUp, row.whole30) : "—"}
                      </Cell>,
                    ];
                  })}
                </Row>
              );
            })}
          </Table>
        );
      })}
    </div>
  );
}

const DEMAND_WORDS = { gap: "Missed: no host", asked: "Asked", served: "Served" } as const;
type DemandMeasure = keyof typeof DEMAND_WORDS;

/** The sessions list behind a cell: the bookings of that class and hour over the same 7 days. */
function behind(cell: DemandCell, measure: DemandMeasure, since: string): string {
  const query = new URLSearchParams({
    demandClass: String(cell.classMb),
    demandHour: String(cell.hour),
    since,
  });
  if (measure === "gap") {
    query.set("state", "NO_HOST_FREE");
  }
  if (measure === "served") {
    query.set("served", "true");
  }
  return `/admin/sessions/?${query.toString()}`;
}

/**
 * What was asked for, what ran and what ended without a host, by GPU class and hour of the reader's day, over the last 7 days. A
 * booking names the memory it needs and not a model, so a class is what was asked for. The table under the heatmap holds
 * every figure again, and each opens the bookings behind it.
 */
function Demand({ cells }: { cells: DemandCell[] }) {
  const [measure, setMeasure] = useListParam("demand", "gap");
  const shown = (measure in DEMAND_WORDS ? measure : "gap") as DemandMeasure;
  const now = useNow("half-minute");
  const since = new Date(now - 7 * 24 * 3_600_000).toISOString();
  if (cells.length === 0) {
    return <Empty title="No bookings in the last 7 days" />;
  }
  const worstFirst = [...cells].sort(
    (one, other) => other.gap - one.gap || other.asked - one.asked || one.hour - other.hour,
  );
  return (
    <div className="flex flex-col gap-4">
      <div className="list-head">
        <SmallSelect
          label="Show"
          name="measure"
          value={shown}
          onChange={setMeasure}
          options={Object.entries(DEMAND_WORDS)}
        />
      </div>
      <Heatmap
        caption={`${DEMAND_WORDS[shown]}: bookings by GPU class and hour of day, India, last 7 days`}
        name={`demand-${shown}`}
        cells={cells.map((cell) => ({ model: cell.gpu, hour: cell.hour, value: cell[shown] }))}
        empty={`${DEMAND_WORDS[shown]}: none in the last 7 days`}
        href={(gpu, hour) => {
          const cell = cells.find((each) => each.gpu === gpu && each.hour === hour);
          return cell ? behind(cell, shown, since) : null;
        }}
      />
      <Table
        caption="Every hour with a booking, the most missed first"
        name="missed-hours"
        columns={["GPU class", "From", "Asked", "Served", "Missed"]}
        plain
      >
        {worstFirst.map((cell) => (
          <Row key={`${cell.classMb}-${cell.hour}`}>
            <Cell>{cell.gpu} GPUs</Cell>
            <Cell className="tabular">{hourHere(cell.hour).label}</Cell>
            {(["asked", "served", "gap"] as const).map((each) => (
              <Cell key={each} className="tabular">
                {cell[each] === 0 ? (
                  0
                ) : (
                  <Link href={behind(cell, each, since)} className="underline underline-offset-4">
                    {cell[each]}
                    <span className="sr-only">
                      {" "}
                      {DEMAND_WORDS[each]}, {cell.gpu} at {hourHere(cell.hour).label}: open these bookings
                    </span>
                  </Link>
                )}
              </Cell>
            ))}
          </Row>
        ))}
      </Table>
    </div>
  );
}

/** Where each check's list is, when it has one. */
const HEALTH_LINKS: Record<string, string> = {
  "settlement reconciliation": "/admin/settlements/",
  "wallet reconciliation": "/admin/money/",
  "inbox targets": "/admin/inbox/",
  "review queue": "/admin/review/",
  scanner: "/admin/images/",
  "agent streams": "/admin/hosts/",
};

/** A step's people as a share of the step before's, or a dash for the first step or one after nobody. */
function share(people: number, before: number | undefined): string {
  return before === undefined || before === 0 ? "—" : `${Math.round((100 * people) / before)}%`;
}

/** Every model the supply knows of, in order. */
function models(supply: Schemas["ControlRoomSupply"]): string[] {
  const names = new Set<string>();
  supply.online?.forEach((row) => names.add(row.model));
  supply.onlineGpuHours.forEach((row) => names.add(row.model));
  return [...names].sort();
}

/** The reconciliations' checks: the strip's dot is green only while both agree with the ledger. */
const RECONCILIATIONS = ["settlement reconciliation", "wallet reconciliation"];

/**
 * The control room's first row (web/DESIGN.md "The admin control room"): up to six equal tiles, each a figure an admin
 * acts on and the way to its list. A tile the admin can't read isn't drawn.
 */
function Strip({ figures }: { figures: ControlRoom }) {
  const can = useCan();
  const counts = useQueueCounts();
  const waiting = useApprovalsWaiting();
  const online = figures.supply?.online;
  const checks = figures.health.filter((check) => RECONCILIATIONS.includes(check.name));
  const agrees = checks.length > 0 && checks.every((check) => check.ok);
  return (
    <ul
      aria-label="At a glance"
      data-testid="at-a-glance"
      className="grid grid-cols-2 overflow-hidden rounded-card border border-hairline bg-surface-1 md:grid-cols-3 xl:auto-cols-fr xl:grid-flow-col xl:divide-x xl:divide-hairline"
    >
      {figures.marketplace && (
        <Figure
          label="Sessions running"
          value={figures.marketplace.sessionsRunning}
          href="/admin/sessions/?state=RUNNING"
        />
      )}
      {figures.supply && (
        <Figure
          label="Hosts online"
          value={online == null ? "—" : online.reduce((sum, row) => sum + row.value, 0)}
          means={online == null ? "unknown just now" : undefined}
          href="/admin/hosts/"
        />
      )}
      {can("queues.read") && (
        <Figure
          label="Inbox"
          value={counts.data ? counts.data.mine + counts.data.unassigned : "—"}
          means={counts.data && counts.data.breaching > 0 ? `${counts.data.breaching} late` : "none late"}
          late={(counts.data?.breaching ?? 0) > 0}
          href="/admin/inbox/"
        />
      )}
      {can("approvals.read") && (
        <Figure label="Approvals waiting" value={waiting.data?.pending ?? "—"} href="/admin/approvals/" />
      )}
      {figures.money && (
        <Figure
          label="GMV today"
          value={formatMoney(figures.money.today.gmvPaise, "INR")}
          href="/admin/money-reports/"
        />
      )}
      {checks.length > 0 && (
        <Figure
          label="Reconciliation"
          value={
            <span className="flex items-center gap-2">
              <span
                aria-hidden="true"
                className={cn("size-2.5 rounded-full", agrees ? "bg-success" : "bg-danger")}
              />
              {agrees ? "Agrees" : "Look at this"}
            </span>
          }
          means="settlements and wallets"
          href={agrees ? "/admin/settlements/" : "/admin/money/"}
        />
      )}
    </ul>
  );
}

function Panel({
  title,
  at,
  stale,
  children,
}: {
  title: string;
  at: string | undefined;
  stale: boolean;
  children: React.ReactNode;
}) {
  return (
    // When its figures were worked out sits quietly in the card's header, as a dashboard's "updated" does; red when stale.
    <Section
      title={title}
      action={
        <p className={stale ? "text-caption text-danger" : "text-caption text-ink-tertiary"}>
          {at ? (
            <RelativeTime value={at} prefix={stale ? "Stale: updated" : "Updated"} />
          ) : (
            "Not worked out yet"
          )}
        </p>
      }
    >
      <div className="flex flex-col gap-4">{children}</div>
    </Section>
  );
}

function Figure({
  label,
  value,
  means,
  late = false,
  href,
}: {
  label: string;
  value: React.ReactNode;
  means?: string | undefined;
  /** Its line is about something past its target: in the danger colour. */
  late?: boolean;
  href: string;
}) {
  // The whole tile is the way to its list.
  return (
    <li>
      <Link
        href={href}
        className="flex h-full min-h-24 flex-col justify-between gap-1 p-4 transition-colors duration-press hover:bg-surface-2"
      >
        <span className="text-caption font-medium text-ink-subtle">{label}</span>
        <span className="tabular text-figure">{value}</span>
        <span className={cn("text-caption", late ? "text-danger" : "text-ink-subtle")}>
          {means ?? "\u00a0"}
        </span>
      </Link>
    </li>
  );
}
