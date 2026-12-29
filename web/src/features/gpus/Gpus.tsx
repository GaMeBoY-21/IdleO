import type { ReactNode } from "react";
import { useLocation, useSearch } from "wouter";
import { useGpu, useGpus, type GpuPage } from "@/api/gpus";
import { useTemplates } from "@/api/queries";
import { FRAME } from "@/components/shell/Layout";
import { AppLink } from "@/components/ui/AppLink";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { PageHeader } from "@/components/ui/Headers";
import { Skeleton } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { templatesOf } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import type { ToRun } from "@/lib/gpu-links";
import { Compare } from "./Compare";
import { Filters } from "./Filters";
import { GpuCards } from "./GpuCards";
import { GpuTable } from "./GpuTable";
import { KindsTaken } from "./KindsTaken";
import { OneGpu } from "./OneGpu";
import { changed, comparedIn, FILTERS, MOST_COMPARED, queryOf, viewOf } from "./search";
import { TellMe } from "./TellMe";

/**
 * The GPUs people can rent (ADR 0087, web/DESIGN.md "Workspace"): cards or a table, ordered and narrowed, up to three side by
 * side, and one GPU's own page (`?id=`). All of it is in the address. With `?service=` or `?template=` the list is the GPUs that
 * can run it, which Home's services and "Run again" lead to. Looking holds nothing.
 */
export function Gpus() {
  const search = new URLSearchParams(useSearch());
  const toRun: ToRun = {
    service: search.get("service"),
    template: search.get("template"),
    from: search.get("from"),
  };
  const id = search.get("id");
  if (id !== null) {
    return <OneGpu key={id} id={id} toRun={toRun} />;
  }
  return viewOf(search) === "compare" ? (
    <SideBySide search={search} toRun={toRun} />
  ) : (
    <List search={search} toRun={toRun} />
  );
}

function List({ search, toRun }: { search: URLSearchParams; toRun: ToRun }) {
  const [, navigate] = useLocation();
  const catalog = useTemplates().data;
  const wanted =
    toRun.template ?? (toRun.service && catalog ? templatesOf(catalog, toRun.service)[0]?.id : undefined);
  const template = catalog?.templates.find((each) => each.id === wanted);
  // A service in the address is asked for by its template, which the catalog names.
  const gpus = useGpus(queryOf(search, wanted ?? undefined), !toRun.service || !!wanted || !!catalog);
  const page = gpus.data;
  const settled = useAfterPaint(page !== undefined);
  const compared = comparedIn(search);
  const change = (next: Record<string, string | null>) => navigate(changed(search, next), { replace: true });
  const onCompare = (gpu: string, picked: boolean) =>
    change({
      compare: (picked ? [...compared, gpu] : compared.filter((each) => each !== gpu)).join(",") || null,
    });
  const table = viewOf(search) === "table";
  const since = staleSince(gpus);
  const list = page && {
    gpus: page.gpus,
    toRun,
    compared,
    onCompare,
    full: compared.length >= MOST_COMPARED,
  };
  const noneFree = page !== undefined && page.known && !page.gpus.some((gpu) => gpu.state === "free");

  return (
    <Frame
      header={
        <PageHeader
          title="GPUs"
          count={page?.known ? page.total : undefined}
          description="Each is someone's own laptop or desktop. You rent the one you pick, at the price you see."
          action={
            // Its room is kept while there's nothing to show either way, so nothing moves when the list arrives.
            <div className={cn("max-md:hidden", !page?.gpus.length && "invisible")}>
              <div role="group" aria-label="View" className="segments">
                {(["cards", "table"] as const).map((view) => (
                  <button
                    key={view}
                    type="button"
                    className="segment"
                    value={view}
                    aria-pressed={table === (view === "table")}
                    onClick={() => change({ view: view === "table" ? "table" : null })}
                  >
                    {view === "table" ? "Table" : "Cards"}
                  </button>
                ))}
              </div>
            </div>
          }
        />
      }
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      {template && (
        <p className="flex flex-wrap items-center gap-x-4 gap-y-2 text-small" data-testid="to-run">
          <span>
            GPUs that can run <strong className="font-medium">{template.name}</strong>
          </span>
          <button
            type="button"
            className="underline underline-offset-4"
            onClick={() => change({ service: null, template: null, from: null })}
          >
            Show every GPU
          </button>
        </p>
      )}
      {(page === undefined || page.online > 0) && <Filters search={search} page={page} onChange={change} />}
      {page === undefined ? (
        gpus.isError ? (
          <ErrorState
            error={gpus.error}
            what="the GPUs"
            onRetry={() => void gpus.refetch()}
            retrying={gpus.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading" data-testid="loading" className="gpu-cards">
            {Array.from({ length: 6 }, (_, key) => (
              <Skeleton key={key} tile className="h-40" />
            ))}
          </div>
        )
      ) : page.gpus.length === 0 ? (
        <Nothing page={page} search={search} onClear={change} />
      ) : table ? (
        <GpuTable {...list!} />
      ) : (
        <GpuCards {...list!} />
      )}
      {page && <Pages page={page} search={search} />}
      {compared.length > 0 && (
        <CompareBar
          count={compared.length}
          href={changed(search, { view: "compare" })}
          onClear={() => change({ compare: null })}
        />
      )}
      {settled && noneFree && <TellMe memoryGb={template && Math.ceil(template.minVramMb / 1024)} />}
      {settled && page?.known && page.online === 0 && <KindsTaken />}
    </Frame>
  );
}

function Frame({ header, children }: { header: ReactNode; children: ReactNode }) {
  return (
    <div className={cn(FRAME, "flex flex-1 flex-col gap-6 pt-4 pb-12 md:pt-6")}>
      {header}
      {children}
    </div>
  );
}

/** An empty list, and the truth of why: nobody online, nothing that fits, or we can't tell. */
function Nothing({
  page,
  search,
  onClear,
}: {
  page: GpuPage;
  search: URLSearchParams;
  onClear: (change: Record<string, string | null>) => void;
}) {
  if (!page.known) {
    return (
      <EmptyState panel title="We can't tell which GPUs are online just now">
        We look again every 15 seconds.
      </EmptyState>
    );
  }
  if (page.online === 0) {
    return (
      <EmptyState panel title="No GPU is online right now">
        These are people&apos;s own laptops, so they come and go through the day.
      </EmptyState>
    );
  }
  const filtered = search.has("free") || FILTERS.some((name) => search.has(name));
  // With nothing narrowing the list there's nothing to take away: the ones online are the person's own, or just gone.
  if (!filtered && !search.has("service") && !search.has("template")) {
    return (
      <EmptyState panel title="No GPU to rent just now">
        We look again every 15 seconds.
      </EmptyState>
    );
  }
  return (
    <EmptyState
      panel
      title={filtered ? "No GPU online fits these filters" : "No GPU online can run this just now"}
      action={
        <Button
          variant="secondary"
          onClick={() =>
            onClear(
              filtered
                ? { free: null, ...Object.fromEntries(FILTERS.map((name) => [name, null])) }
                : { service: null, template: null, from: null },
            )
          }
        >
          {filtered ? "Clear the filters" : "Show every GPU"}
        </Button>
      }
    />
  );
}

/** The next and the earlier ones, when more fit than one page holds. */
function Pages({ page, search }: { page: GpuPage; search: URLSearchParams }) {
  const at = Number(search.get("at") ?? "0") || 0;
  if (page.nextOffset == null && at === 0) {
    return null;
  }
  return (
    <nav aria-label="Pages" className="flex justify-center gap-2">
      {at > 0 && (
        <AppLink href={changed(search, { at: null })} className={buttonClasses("secondary")}>
          Back to the first
        </AppLink>
      )}
      {page.nextOffset != null && (
        <AppLink
          href={changed(search, { at: String(page.nextOffset) })}
          data-testid="show-more"
          className={buttonClasses("secondary")}
        >
          Show more
        </AppLink>
      )}
    </nav>
  );
}

/** What's picked to compare, held at the foot of the window until it's opened or cleared. */
function CompareBar({ count, href, onClear }: { count: number; href: string; onClear: () => void }) {
  return (
    <div className="compare-bar" data-testid="compare-bar">
      <span className="text-small" aria-live="polite">
        {count === 1 ? "1 GPU picked. Pick another to compare." : `${count} GPUs picked`}
      </span>
      <Button variant="ghost" onClick={onClear}>
        Clear
      </Button>
      {count > 1 && (
        <AppLink href={href} data-testid="open-compare" className={buttonClasses("secondary")}>
          Compare
        </AppLink>
      )}
    </div>
  );
}

function SideBySide({ search, toRun }: { search: URLSearchParams; toRun: ToRun }) {
  const [, navigate] = useLocation();
  const ids = comparedIn(search);
  // A comparison is of three at most, so its queries are three, always in the same order.
  const queries = [useGpu(ids[0] ?? null), useGpu(ids[1] ?? null), useGpu(ids[2] ?? null)];
  const asked = queries.slice(0, ids.length);
  const gpus = asked.flatMap((query) => (query.data && !query.isError ? [query.data] : []));
  const loading = asked.some((query) => query.isPending);
  const gone = !loading && gpus.length < ids.length;
  const back = changed(search, { view: null });
  return (
    <Frame header={<PageHeader title="Compare" trail={[{ href: back, label: "GPUs" }]} />}>
      {gone && gpus.length > 0 && (
        <Banner tone="info">One you picked isn&apos;t online any more, so it isn&apos;t here.</Banner>
      )}
      {loading ? (
        <Skeleton tile className="h-96 w-full" />
      ) : gpus.length === 0 ? (
        <EmptyState
          panel
          title={ids.length === 0 ? "Nothing to compare yet" : "None of these is online any more"}
          action={
            <AppLink href="/browse/" className={buttonClasses("secondary")}>
              Pick GPUs to compare
            </AppLink>
          }
        />
      ) : (
        <Compare
          gpus={gpus}
          toRun={toRun}
          onRemove={(id) =>
            navigate(changed(search, { compare: ids.filter((each) => each !== id).join(",") || null }), {
              replace: true,
            })
          }
        />
      )}
    </Frame>
  );
}
