import { formatMoney } from "@/lib/money";
import { useHost } from "@/api/hosting";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { PageTitle } from "@/components/ui/Headers";
import { Tile } from "@/components/ui/Tile";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { ApiError } from "@/api/errors";
import { useNow } from "@/lib/clock";
import { appLine, machineState } from "@/lib/hosting";
import { MIRRORED_FIX } from "@/lib/machine-privacy";
import { formatTime } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { useWide } from "@/lib/media";
import { lazy, Suspense } from "react";
import { HostFlow } from "@/components/shell/HostFlow";
import { useAfterPaint } from "@/lib/after-first-screen";
import { StatusChip } from "@/components/ui/StatusChip";
import { MessageRow } from "@/features/messages/MessageRow";
import { GpuLine, PrivacyLine, RatingLine, ReliabilityLine, RightNow } from "./MachineFigures";
import { RatingsCard } from "./RatingsCard";
import { HealthCard } from "./HealthCard";
import { LaptopNotices } from "./LaptopNotices";
import { MachineLink } from "./MachineLink";
import { ManageMachine } from "./ManageMachine";
import { PauseControl } from "./PauseControl";
import { StopControls } from "./StopControls";
import { useHostId } from "@/lib/use-host-id";
import { HOST_PATHS, laptopSessionsPath, pricePath } from "@/sites/host/paths";

// Run self-test is the last thing on the page and not needed for its first paint: its code and its request wait for the
// paint, like the Credit page's forms, so they never compete with what the paint waits for (ADR 0018).
const SelfTestPanel = lazy(() =>
  import("./SelfTestPanel").then((module) => ({ default: module.SelfTestPanel })),
);
const RuledOutJobs = lazy(() =>
  import("./RuledOutJobs").then((module) => ({ default: module.RuledOutJobs })),
);

/** Figures updated before this were restored from an earlier visit (src/api/persisted-cache.ts). */
const PAGE_OPENED_AT = Date.now();

/**
 * One machine (designed for the phone first): in the raised card its state, name and rating, then its GPU with
 * temperature and use against the limit, what it's running now and what that has earned so far, rows to its price and
 * limits, the sessions it ran, and renaming or removing it, with what a job can use under them; Pause hosting or Resume is
 * right under its name, and Run self-test is last, so what it shows as it loads and runs moves nothing. The raised card also says how reliable the
 * machine has been.
 */
export function Machine() {
  const id = useHostId();
  const host = useHost(id);
  const now = useNow("half-minute");
  const painted = useAfterPaint();
  const wide = useWide();
  useTitle(host.data?.name ?? "Laptop");
  const since = staleSince(host);

  if (id === null) {
    return (
      <HostFlow back={HOST_PATHS.laptops} backLabel="Laptops" title="Laptop">
        <EmptyState title="No laptop chosen">Choose one from Laptops.</EmptyState>
      </HostFlow>
    );
  }
  if (!host.data) {
    const gone =
      host.isError &&
      host.error instanceof ApiError &&
      (host.error.status === 404 || host.error.status === 410);
    return (
      <HostFlow back={HOST_PATHS.laptops} backLabel="Laptops" title="Laptop">
        {host.isError ? (
          gone ? (
            <EmptyState title="This laptop isn't here">
              It may have been removed. The others are in Laptops.
            </EmptyState>
          ) : (
            <ErrorState
              error={host.error}
              what="this laptop"
              onRetry={() => void host.refetch()}
              retrying={host.isFetching}
            />
          )
        ) : (
          <MachineSkeleton />
        )}
      </HostFlow>
    );
  }

  const machine = host.data;
  const restored = host.isFetching && !host.isRefetchError && host.dataUpdatedAt < PAGE_OPENED_AT;
  const state = machineState(machine, now);
  const listing = machine.listing;
  const chip = <StatusChip domain="machine" state={state.kind} label={state.label} testId="machine-chip" />;
  const onlineLine = restored ? (
    <>
      Updated <span className="tabular">{formatTime(host.dataUpdatedAt)}</span> · refreshing
    </>
  ) : machine.mirroredNetwork ? (
    MIRRORED_FIX
  ) : machine.online && machine.onlineSince ? (
    <>
      Online since <RelativeTime value={machine.onlineSince} /> · {appLine(machine)}
    </>
  ) : (
    "The host app on it isn't connected."
  );
  const message = machine.currentSession && (
    <MessageRow sessionId={machine.currentSession.sessionId} to="renter" enabled />
  );
  const links = (
    <>
      <MachineLink
        href={pricePath(machine.id)}
        title="Price and limits"
        detail={
          listing
            ? `${formatMoney(listing.pricePerHour)} an hour · stops above ${listing.gpuTempCapC}°C`
            : "Not set yet"
        }
      />
      <MachineLink
        href={laptopSessionsPath(machine.id)}
        title="Sessions it ran"
        detail="What ran here, and what each earned"
      />
      <ManageMachine key={machine.id} host={machine} />
    </>
  );
  // Last on its side, so that its answer arriving, and the list of checks a run shows, move nothing below it (layout shift 0).
  const selfTest = painted && (
    <Suspense fallback={null}>
      <SelfTestPanel host={machine} />
    </Suspense>
  );
  // Nothing at all when it can take every job.
  const ruledOut = painted && (
    <Suspense fallback={null}>
      <RuledOutJobs hostId={machine.id} />
    </Suspense>
  );
  if (wide) {
    return (
      <HostFlow
        back={HOST_PATHS.laptops}
        backLabel="Laptops"
        title={machine.name}
        lede={
          <span className="flex flex-wrap items-center gap-x-2 gap-y-1">
            {chip}
            <span>{onlineLine}</span>
          </span>
        }
      >
        {since !== null && <StaleNotice updatedAt={since} />}
        <LaptopNotices host={machine} />
        <div className="grid grid-cols-1 items-start gap-4 xl:cols-ended">
          <div className="flex min-w-0 flex-col gap-4">
            <div className="figures machine-figures">
              <RightNow host={machine} />
              <GpuLine host={machine} />
            </div>
            {ruledOut}
            <HealthCard key={machine.id} host={machine} />
            <RatingsCard host={machine} />
            {selfTest}
          </div>
          <div className="flex min-w-0 flex-col gap-4">
            <div className="stack">
              <PauseControl host={machine} />
              <StopControls host={machine} />
              {message}
              {links}
              <div className="p-4">
                <ReliabilityLine host={machine} />
              </div>
              <PrivacyLine host={machine} />
            </div>
          </div>
        </div>
      </HostFlow>
    );
  }
  return (
    <HostFlow
      back={HOST_PATHS.laptops}
      backLabel="Laptops"
      title={machine.name}
      summary={
        <Tile tone="raised" className="flex flex-col gap-2">
          {chip}
          <PageTitle variant="panel">{machine.name}</PageTitle>
          <p className="min-h-5 text-small text-ink-subtle">{onlineLine}</p>
          <RatingLine host={machine} />
          <ReliabilityLine host={machine} />
        </Tile>
      }
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      <LaptopNotices host={machine} />
      <PauseControl host={machine} />
      <StopControls host={machine} />
      <GpuLine host={machine} />
      <RightNow host={machine} />
      {ruledOut}
      {message}
      <div className="stack">
        {links}
        <PrivacyLine host={machine} />
      </div>
      <HealthCard key={machine.id} host={machine} />
      <RatingsCard host={machine} />
      {selfTest}
    </HostFlow>
  );
}

/** The machine's frame before it arrives: the same blocks, the same heights. */
function MachineSkeleton() {
  const wide = useWide();
  if (wide) {
    return (
      <div
        role="status"
        aria-label="Loading this laptop"
        className="grid grid-cols-1 items-start gap-4 xl:cols-ended"
      >
        <div className="flex flex-col gap-4">
          <Skeleton tile className="h-24 w-full" />
          <Skeleton tile className="h-32 w-full" />
        </div>
        <Skeleton tile className="h-host-panel w-full" />
      </div>
    );
  }
  return (
    <div role="status" aria-label="Loading this laptop" className="flex flex-col gap-4">
      <Tile tone="raised" className="flex flex-col gap-2">
        <Skeleton className="h-9 w-1/3 rounded-full" />
        <SkeletonLine size="title" width="w-2/3" />
        <SkeletonLine size="small" width="w-1/2" />
        <SkeletonLine size="small" width="w-1/3" />
      </Tile>
      <Tile className="flex min-h-18 flex-col gap-1">
        <SkeletonLine size="section" width="w-1/2" />
        <SkeletonLine size="small" width="w-2/3" />
      </Tile>
      <Skeleton tile className="h-32 w-full" />
      <Skeleton tile className="h-18 w-full" />
      <Skeleton tile className="h-18 w-full" />
    </div>
  );
}
