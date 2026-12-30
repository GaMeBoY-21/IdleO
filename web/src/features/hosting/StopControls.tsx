import { useState } from "react";
import { useEmergencyStop, useEndMaintenance, useMaintenance, type Host } from "@/api/hosting";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Tile } from "@/components/ui/Tile";
import { useNow } from "@/lib/clock";
import { maintenanceLine } from "@/lib/hosting";
import { problemMessage } from "@/lib/problems";

/**
 * The emergency stop and planned maintenance (ADR 0107), apart from Pause, which lets a running job finish. The stop asks
 * nothing first: it's for when something is wrong now, and the words under it say what it costs.
 */
export function StopControls({ host }: { host: Host }) {
  return (
    <>
      <EmergencyStop host={host} />
      <Maintenance host={host} />
    </>
  );
}

function EmergencyStop({ host }: { host: Host }) {
  const stop = useEmergencyStop(host.id);
  const stopped = Boolean(host.emergencyStoppedAt);
  return (
    <Tile
      as="section"
      aria-label="Emergency stop"
      className="flex flex-col gap-2"
      data-state={stopped ? "stopped" : "ready"}
    >
      {stop.error && <Banner tone="danger">{problemMessage(stop.error)}</Banner>}
      {stopped ? (
        <>
          <p className="text-small text-ink-subtle">
            Stopped. Nothing runs, and no job is taken, until you turn it back on.
          </p>
          <Button block busy={stop.isPending} onClick={() => stop.mutate(false)} data-testid="turn-back-on">
            Turn back on
          </Button>
        </>
      ) : (
        <>
          <Button
            block
            variant="danger"
            busy={stop.isPending}
            onClick={() => stop.mutate(true)}
            data-testid="stop-now"
          >
            Stop now
          </Button>
          <p className="text-small text-ink-subtle">
            Ends any job at once and takes none until you turn it back on. The renter isn't charged for what's
            lost, and it counts in this laptop's reliability, as any job cut off does. With no internet, use
            the IdleO window on the laptop.
          </p>
        </>
      )}
    </Tile>
  );
}

/** A `datetime-local` value for a time, in the browser's own time zone. */
const toField = (at: number): string => {
  const local = new Date(at - new Date(at).getTimezoneOffset() * 60_000);
  return local.toISOString().slice(0, 16);
};

const fromField = (value: string): string | null => (value ? new Date(value).toISOString() : null);

function Maintenance({ host }: { host: Host }) {
  const now = useNow("half-minute");
  const plan = useMaintenance(host.id);
  const end = useEndMaintenance(host.id);
  const [open, setOpen] = useState(false);
  const [from, setFrom] = useState("");
  const [until, setUntil] = useState("");
  const planned = maintenanceLine(host, now);
  const error = plan.error ?? end.error;

  return (
    <Tile
      as="section"
      aria-label="Maintenance"
      className="flex flex-col gap-2"
      data-state={planned ? "planned" : open ? "choosing" : "none"}
    >
      {error && <Banner tone="danger">{problemMessage(error)}</Banner>}
      {planned ? (
        <>
          <p className="text-small text-ink-subtle">{planned}</p>
          <Button
            block
            variant="secondary"
            busy={end.isPending}
            onClick={() => end.mutate()}
            data-testid="end-maintenance"
          >
            End maintenance
          </Button>
        </>
      ) : open ? (
        <form
          className="flex flex-col gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            plan.mutate(
              { from: fromField(from), until: fromField(until) },
              { onSuccess: () => setOpen(false) },
            );
          }}
        >
          <Field
            label="No new jobs from"
            name="from"
            type="datetime-local"
            value={from}
            min={toField(now)}
            onChange={(event) => setFrom(event.target.value)}
            hint="Empty for now. A job still running then is saved and moves to another laptop."
          />
          <Field
            label="Until"
            name="until"
            type="datetime-local"
            value={until}
            min={from || toField(now)}
            onChange={(event) => setUntil(event.target.value)}
            hint="Empty to end it yourself."
          />
          <div className="flex flex-col gap-2 md:flex-row-reverse">
            <Button
              block
              type="submit"
              variant="secondary"
              busy={plan.isPending}
              data-testid="plan-maintenance"
            >
              Plan maintenance
            </Button>
            <Button
              block
              type="button"
              variant="secondary"
              data-testid="keep-hosting"
              onClick={() => {
                setOpen(false);
                plan.reset();
              }}
            >
              Cancel
            </Button>
          </div>
        </form>
      ) : (
        <>
          <Button block variant="secondary" onClick={() => setOpen(true)} data-testid="maintenance">
            Plan maintenance
          </Button>
          <p className="text-small text-ink-subtle">
            No new jobs from a time you pick, for cleaning, repairs or updates. It doesn't count against this
            laptop.
          </p>
        </>
      )}
    </Tile>
  );
}
