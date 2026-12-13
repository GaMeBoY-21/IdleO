import { Link } from "wouter";
import { isLive, type Session } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { Money } from "@/components/ui/Money";
import { buttonClasses } from "@/components/ui/Button";
import { SectionHeader } from "@/components/ui/Headers";
import { StatusChip } from "@/components/ui/StatusChip";
import { cn } from "@/lib/cn";
import { useNow } from "@/lib/clock";
import { offeredServices, serviceOf } from "@/lib/catalog";
import { gpuName } from "@/lib/gpu";
import { bookFrom, costSoFar } from "@/lib/sessions";
import { formatDuration } from "@/lib/time";

type Catalog = components["schemas"]["TemplateList"];

/** How many sessions the table shows. */
export const RECENT = 4;

/** "Fine-tune a model · Standard": the service, and the preset it was run with when it had one. */
export function sessionLabel(session: Session, catalog: Catalog): string {
  const service = serviceOf(catalog, session.templateId)?.name;
  const template = catalog.templates.find((candidate) => candidate.id === session.templateId);
  const chosen = Object.entries(session.presets)
    .map(
      ([name, id]) =>
        template?.questions
          .find((question) => question.name === name)
          ?.options.find((option) => option.id === id)?.label,
    )
    .find((label) => label !== undefined);
  return [service ?? template?.name ?? session.templateId, chosen].filter(Boolean).join(" · ");
}

/** How long a session ran, in one format for every row ("22 min", "6 min 10 s"); a live one's counts on. */
function Ran({ session, live }: { session: Session; live: boolean }) {
  if (!session.startedAt) {
    return <>—</>;
  }
  return live ? (
    <Running from={session.startedAt} />
  ) : (
    <>{formatDuration(session.startedAt, session.endedAt ?? session.startedAt)}</>
  );
}

function Running({ from }: { from: string }) {
  const now = useNow("second");
  return <>{formatDuration(from, now)}</>;
}

/**
 * "Recent sessions" (web/DESIGN.md "Home"): a table of the last few, a live one first with its time and cost so far:
 * what each was, its GPU, its state, how long it ran and what it cost, and one action at the row's end, shown on hover
 * or focus (always on a touch screen): "Run again" for a service Home offers, "Open" for the rest. With none, Home
 * leaves it out.
 */
export function RecentSessions({ sessions, catalog }: { sessions: Session[]; catalog: Catalog }) {
  const shown = [...sessions.filter(isLive), ...sessions.filter((session) => !isLive(session))].slice(
    0,
    RECENT,
  );
  const offered = new Set(offeredServices(catalog).map((service) => service.id));
  if (shown.length === 0) {
    return null;
  }
  return (
    <section aria-labelledby="recent-title" className="flex min-w-0 flex-col gap-2">
      <SectionHeader
        id="recent-title"
        action={
          <Link href="/sessions/" className={buttonClasses("secondary")}>
            All sessions
          </Link>
        }
      >
        Recent sessions
      </SectionHeader>
      <DataTable
        caption="Recent sessions"
        columns={[
          { label: "What" },
          { label: "GPU", width: "w-40" },
          { label: "Status", width: "w-32" },
          { label: "Ran", numeric: true, width: "w-28" },
          { label: "Cost", numeric: true, width: "w-32" },
          { label: "Action", hidden: true, width: "w-32" },
        ]}
      >
        {shown.map((session) => {
          const live = isLive(session);
          const service = serviceOf(catalog, session.templateId);
          const again = !live && service !== undefined && offered.has(service.id);
          const label = sessionLabel(session, catalog);
          const open = `/session/?id=${session.id}`;
          return (
            <DataRow key={session.id} className="group">
              <DataCell className="max-w-0">
                <Link href={open} title={label} className="block truncate text-ink hover:underline">
                  {label}
                </Link>
              </DataCell>
              <DataCell className="whitespace-nowrap text-ink-muted">
                {session.gpu ? gpuName(session.gpu.model) : "—"}
              </DataCell>
              <DataCell>
                <StatusChip domain="session" state={session.state} size="sm" />
              </DataCell>
              <DataCell numeric className="whitespace-nowrap">
                <Ran session={session} live={live} />
              </DataCell>
              <DataCell numeric className="whitespace-nowrap">
                <Money paise={live ? costSoFar(session) : session.chargedPaise} />
                {live && <span className="text-ink-subtle"> so far</span>}
              </DataCell>
              <DataCell className="text-end whitespace-nowrap">
                <Link
                  href={again ? bookFrom(session) : open}
                  className={cn(
                    buttonClasses("secondary"),
                    "opacity-0 group-hover:opacity-100 focus-visible:opacity-100 group-focus-within:opacity-100 pointer-coarse:opacity-100",
                  )}
                >
                  {again ? "Run again" : "Open"}
                  <span className="sr-only"> {label}</span>
                </Link>
              </DataCell>
            </DataRow>
          );
        })}
      </DataTable>
    </section>
  );
}
