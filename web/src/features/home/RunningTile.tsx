import type { Session } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { Money } from "@/components/ui/Money";
import { TileLabel, TileLink } from "@/components/ui/Tile";
import { Elapsed } from "@/components/ui/Time";
import { headline } from "@/features/flow/headline";
import { serviceOf } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { gpuName } from "@/lib/gpu";
import { costSoFar } from "@/lib/sessions";

type Catalog = components["schemas"]["TemplateList"];

/**
 * A live session, as the night panel on Home (approved reference `AppHome`): the volt dot and "Running now", the GPU,
 * what it's doing, then the time at 54 px and the cost so far in volt. The whole tile opens the session. Before it
 * runs there is no time or cost yet, and it says nothing is charged. On a phone it is the two-by-two tile at the top of
 * the grid; from 768 px (`wide`) it sits in a row of panels.
 */
export function RunningTile({
  session,
  catalog,
  wide = false,
}: {
  session: Session;
  catalog: Catalog;
  wide?: boolean;
}) {
  const running = session.state === "RUNNING";
  const doing = serviceOf(catalog, session.templateId)?.runningLabel ?? "Running";
  const gpu = session.gpu ? gpuName(session.gpu.model) : null;
  if (wide) {
    // From 768 px, one calm row: what it's doing and where, then the time and the cost so far, and the way in.
    return (
      <TileLink
        href={`/session/?id=${session.id}`}
        size="md"
        className="flex-row flex-wrap items-center justify-between gap-4 px-6"
      >
        <span className="flex min-w-0 flex-col gap-1">
          <TileLabel className="flex items-center gap-2 text-live">
            <span
              aria-hidden="true"
              className={cn("size-2 rounded-full bg-live", running && "motion-safe:animate-pulse")}
            />
            {running ? "Running now" : headline(session, catalog)}
          </TileLabel>
          <span className="text-card font-semibold text-ink">
            {doing}
            {gpu && <span className="font-normal text-ink-muted"> on {gpu}</span>}
          </span>
        </span>
        {session.startedAt ? (
          <span className="flex items-baseline gap-4 tabular">
            <span className="text-title">
              <span className="sr-only">Running for </span>
              <Elapsed from={session.startedAt} />
            </span>
            <span className="text-card text-ink-muted">
              <Money paise={costSoFar(session)} /> so far
            </span>
          </span>
        ) : (
          <span className="text-small text-ink-subtle">Nothing is charged until it runs</span>
        )}
      </TileLink>
    );
  }
  return (
    <TileLink href={`/session/?id=${session.id}`} tone="raised" size="md" className="col-span-2 row-span-2">
      <TileLabel className="flex items-center gap-2 text-live">
        <span
          aria-hidden="true"
          className={cn("size-2 rounded-full bg-live", running && "motion-safe:animate-pulse")}
        />
        {running ? "Running now" : headline(session, catalog)}
      </TileLabel>
      <span className="flex flex-col gap-1">
        <span className="text-small text-ink-muted">
          {doing}
          {gpu ? ` on ${gpu}` : ""}
        </span>
        {session.startedAt ? (
          <span className="flex flex-wrap items-baseline gap-x-4 tabular">
            <span className="text-timer">
              <span className="sr-only">Running for </span>
              <Elapsed from={session.startedAt} />
            </span>
            <span className="text-card text-ink-muted">
              <Money paise={costSoFar(session)} /> so far
            </span>
          </span>
        ) : (
          <span className="text-card font-semibold">Nothing is charged until it runs</span>
        )}
      </span>
    </TileLink>
  );
}
