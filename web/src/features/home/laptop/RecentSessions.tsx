import { ArrowRight } from "lucide-react";
import { Link } from "wouter";
import { isLive, type Session } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { Money } from "@/components/ui/Money";
import { buttonClasses } from "@/components/ui/Button";
import { Elapsed } from "@/components/ui/Time";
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

/**
 * "Recent sessions", a section with no box around it (web/DESIGN.md "Layout"): a table of the last few, with what each
 * was, its GPU, how long it ran and what it cost, and "Run again". A live one shows a volt dot, its time ticking and its
 * cost so far, and "Open". Run again is offered only for services Home shows. With none, Home leaves it out.
 */
export function RecentSessions({ sessions, catalog }: { sessions: Session[]; catalog: Catalog }) {
  const shown = sessions.slice(0, RECENT);
  const offered = new Set(offeredServices(catalog).map((service) => service.id));
  if (shown.length === 0) {
    return null;
  }
  return (
    <section aria-labelledby="recent-title" className="flex min-h-0 min-w-0 flex-col gap-2">
      <div className="flex min-h-control items-center justify-between gap-2">
        <h2 id="recent-title" className="text-section">
          Recent sessions
        </h2>
        <Link
          href="/sessions/"
          className="inline-flex min-h-control items-center gap-1 text-small text-ink-subtle transition-colors duration-press hover:text-ink"
        >
          All sessions
          <ArrowRight aria-hidden="true" className="size-4" strokeWidth={1.75} />
        </Link>
      </div>
      <DataTable
        caption="Recent sessions"
        columns={[
          { label: "What" },
          { label: "GPU" },
          { label: "Ran", numeric: true },
          { label: "Cost", numeric: true },
          { label: "Action", hidden: true },
        ]}
      >
        {shown.map((session) => {
          const live = isLive(session);
          const service = serviceOf(catalog, session.templateId);
          const again = !live && service !== undefined && offered.has(service.id);
          const label = sessionLabel(session, catalog);
          return (
            <DataRow key={session.id}>
              <DataCell className="w-1/2 max-w-0">
                <Link
                  href={`/session/?id=${session.id}`}
                  title={label}
                  className="flex min-w-0 items-center gap-2 text-ink hover:underline"
                >
                  {live && (
                    <span
                      aria-hidden="true"
                      className="size-2 shrink-0 rounded-full bg-live motion-safe:animate-pulse"
                    />
                  )}
                  <span className="truncate">{label}</span>
                </Link>
              </DataCell>
              <DataCell className="whitespace-nowrap text-ink-muted">
                {session.gpu ? gpuName(session.gpu.model) : "—"}
              </DataCell>
              <DataCell numeric className="whitespace-nowrap">
                {session.startedAt ? (
                  live ? (
                    <Elapsed from={session.startedAt} />
                  ) : (
                    formatDuration(session.startedAt, session.endedAt ?? session.startedAt)
                  )
                ) : (
                  "—"
                )}
              </DataCell>
              <DataCell numeric>
                <Money paise={live ? costSoFar(session) : session.chargedPaise} />
                {live && <span className="sr-only"> so far</span>}
              </DataCell>
              <DataCell className="text-right whitespace-nowrap">
                {live ? (
                  <Link href={`/session/?id=${session.id}`} className={buttonClasses("ghost")}>
                    Open
                  </Link>
                ) : again ? (
                  <Link href={bookFrom(session)} className={buttonClasses("ghost")}>
                    Run again
                  </Link>
                ) : null}
              </DataCell>
            </DataRow>
          );
        })}
      </DataTable>
    </section>
  );
}
