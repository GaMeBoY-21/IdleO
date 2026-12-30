import { useState } from "react";
import { useHostHealth, type HealthDay, type Host } from "@/api/hosting";
import { Bars, BarsSkeleton } from "@/components/ui/Bars";
import { Button } from "@/components/ui/Button";
import { KeyValueList } from "@/components/ui/KeyValues";
import { ErrorState } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { formatDay, formatDayMonth } from "@/lib/time";

/** Temperatures are drawn above this, so a few degrees between days can be seen. */
const BARS_FROM_C = 30;
/** Every so many bars is dated under itself. */
const DATED_EVERY = 7;

const billions = (gflops: number) => `${gflops.toLocaleString("en-IN")} billion calculations a second`;

const power = (watts?: number | null, limit?: number | null) =>
  !watts ? "The GPU doesn't say" : limit ? `${watts} W of ${limit} W` : `${watts} W`;

/**
 * Healthy, or slowed and by what (ADR 0107): the laptop's newest measurement, which comes with it and so moves nothing as
 * the page loads, and the last 30 days, asked for only when they're wanted.
 */
export function HealthCard({ host }: { host: Host }) {
  const [open, setOpen] = useState(false);
  const health = host.health;
  return (
    <Tile
      as="section"
      aria-labelledby="health-title"
      className="flex flex-col gap-4"
      data-testid="health-card"
    >
      <h2 id="health-title" className="text-section">
        Health
      </h2>
      {health ? (
        <>
          <p
            className={cn("max-w-prose text-small", health.verdict !== "healthy" && "font-medium")}
            data-testid="health-note"
            data-verdict={health.verdict}
          >
            {health.note}
          </p>
          <KeyValueList
            layout="facts"
            items={[
              [
                "Steady speed, when hot",
                health.steadyGflops > 0 ? billions(health.steadyGflops) : "Stopped before it got there",
              ],
              ["In the first minute", billions(health.firstMinuteGflops)],
              ["Hottest", `${health.maxTempC}°C`],
              ["Power", power(health.powerW, health.powerLimitW)],
            ]}
          />
          <p className="text-caption text-ink-subtle">Measured {formatDay(health.measuredAt)}.</p>
        </>
      ) : (
        <p className="max-w-prose text-small text-ink-subtle">
          Not measured yet. The app measures it for ten minutes when the laptop is idle and plugged in.
        </p>
      )}
      {open ? (
        <History id={host.id} />
      ) : (
        <Button
          variant="ghost"
          className="btn-start"
          data-testid="health-history"
          onClick={() => setOpen(true)}
        >
          Show the last 30 days
        </Button>
      )}
    </Tile>
  );
}

function History({ id }: { id: string }) {
  const history = useHostHealth(id);
  if (!history.data) {
    return history.isError ? (
      <ErrorState
        error={history.error}
        what="the last 30 days"
        onRetry={() => void history.refetch()}
        retrying={history.isFetching}
      />
    ) : (
      <BarsSkeleton count={30} />
    );
  }
  const days = history.data.days;
  if (days.length === 0) {
    return (
      <p className="text-small text-ink-subtle">Nothing yet: each day shows here once the laptop was on.</p>
    );
  }
  const sum = (of: (day: HealthDay) => number) => days.reduce((total, day) => total + of(day), 0);
  const powered = days.flatMap((day) => (day.powerAvgW == null ? [] : [day.powerAvgW]));
  const newest = days[days.length - 1];
  return (
    <div className="flex flex-col gap-4" data-testid="health-days">
      {history.isError && <p className="text-caption text-warning">Couldn't refresh; these may be old.</p>}
      <h3 className="text-small font-medium">Hottest the GPU got each day</h3>
      <Bars
        label="Hottest the GPU got each day"
        bars={days.map((day, index) => ({
          key: day.date,
          value: Math.max(0, (day.tempMaxC ?? 0) - BARS_FROM_C),
          label: (days.length - 1 - index) % DATED_EVERY === 0 ? formatDayMonth(day.date) : "",
          spoken: `${formatDay(day.date)}: ${day.tempMaxC == null ? "no temperature" : `${day.tempMaxC}°C`}`,
        }))}
      />
      <KeyValueList
        layout="facts"
        items={[
          ["Hours connected", String(Math.round(sum((day) => day.minutesOnline) / 60))],
          ["Minutes too hot", String(sum((day) => day.minutesHot))],
          ["Times it went offline", String(sum((day) => day.timesOffline))],
          ["Jobs lost", String(sum((day) => day.sessionsLost))],
          [
            "Self-tests",
            `${sum((day) => day.selfTestsPassed)} passed, ${sum((day) => day.selfTestsFailed)} failed`,
          ],
          [
            "Power while connected",
            powered.length > 0
              ? `${Math.round(powered.reduce((total, watts) => total + watts, 0) / powered.length)} W on average`
              : "The GPU doesn't say",
          ],
          ["App", newest?.agentVersion ?? "Not known"],
          ["NVIDIA driver", newest?.driverVersion ?? "Not known"],
        ]}
      />
    </div>
  );
}
