import type { ReactNode } from "react";
import { notOnline, useGpu, type Gpu } from "@/api/gpus";
import { useTemplates, type Template } from "@/api/queries";
import { FRAME } from "@/components/shell/Layout";
import { AppLink } from "@/components/ui/AppLink";
import { buttonClasses } from "@/components/ui/Button";
import { PageHeader, SectionHeader } from "@/components/ui/Headers";
import { Hint } from "@/components/ui/Hint";
import { KeyValueList, StatGrid, StatTile } from "@/components/ui/KeyValues";
import { Skeleton } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { offeredServices, templatesOf } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { gigabytes, gpuName } from "@/lib/gpu";
import { gpusHref, rentHref, type ToRun } from "@/lib/gpu-links";
import { formatMoney } from "@/lib/money";
import { dateFormat } from "@/lib/region";
import { FIGURES } from "./figures";
import { RentLink } from "./RentLink";
import { FreeState } from "./State";

const HOURS = [1, 4, 12];
/** At the top, in the strip; the rest are the facts under it. */
const HEAD = ["gpu-memory", "speed", "reliability", "download"];
/** With the price, in the card beside them. */
const BESIDE = ["price"];

const day = dateFormat({ day: "numeric", month: "short" });

/** Everything known about one GPU, what it can run, what 1, 4 and 12 hours cost, and Rent. */
export function OneGpu({ id, toRun }: { id: string; toRun: ToRun }) {
  const gpu = useGpu(id);
  const offline = notOnline(gpu.error);
  if (offline) {
    return (
      <Frame title="GPU" toRun={toRun}>
        <EmptyState
          panel
          title="This GPU isn't online any more"
          action={
            <AppLink href={gpusHref(toRun)} className={buttonClasses("secondary")}>
              See the GPUs that are
            </AppLink>
          }
        >
          Its owner closed the laptop or paused it.
        </EmptyState>
      </Frame>
    );
  }
  if (!gpu.data) {
    return (
      <Frame title="GPU" toRun={toRun}>
        {gpu.isError ? (
          <ErrorState
            error={gpu.error}
            what="this GPU"
            onRetry={() => void gpu.refetch()}
            retrying={gpu.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading" data-testid="loading" className="flex flex-col gap-4">
            <Skeleton tile className="h-24 w-full" />
            <Skeleton tile className="h-24 w-full" />
          </div>
        )}
      </Frame>
    );
  }
  return (
    <Frame title={gpuName(gpu.data.model)} toRun={toRun} action={<FreeState gpu={gpu.data} />}>
      <Known gpu={gpu.data} toRun={toRun} />
    </Frame>
  );
}

function Frame({
  title,
  toRun,
  action,
  children,
}: {
  title: string;
  toRun: ToRun;
  action?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className={cn(FRAME, "flex flex-1 flex-col gap-6 pt-4 pb-12 md:pt-6")}>
      <PageHeader title={title} trail={[{ href: gpusHref(toRun), label: "GPUs" }]} action={action} />
      {children}
    </div>
  );
}

function Known({ gpu, toRun }: { gpu: Gpu; toRun: ToRun }) {
  const value = (figure: (typeof FIGURES)[number]) =>
    figure.value(gpu) ?? <span className="font-normal text-ink-subtle">{figure.missing}</span>;
  const facts = FIGURES.filter(({ id }) => !HEAD.includes(id) && !BESIDE.includes(id));
  return (
    <div className="grid grid-cols-1 items-start gap-x-10 gap-y-6 xl:cols-book">
      <StatGrid>
        {FIGURES.filter(({ id }) => HEAD.includes(id)).map((figure) => (
          <StatTile
            key={figure.id}
            label={
              figure.id === "speed" ? (
                <span className="inline-flex items-center gap-1">
                  Speed
                  <Hint about="Speed">
                    Our app runs the same test on every laptop&apos;s own GPU. Higher is faster: twice the
                    number is twice the work in the same time.
                  </Hint>
                </span>
              ) : (
                figure.label
              )
            }
            note={
              figure.id === "speed" && gpu.speedMeasuredOn
                ? `Measured ${day(gpu.speedMeasuredOn)}`
                : undefined
            }
          >
            {value(figure)}
          </StatTile>
        ))}
      </StatGrid>
      {/* On a phone, before the details: what it costs, and Rent. */}
      <Tile
        as="section"
        aria-label="Price"
        className="flex flex-col gap-4 xl:sticky xl:top-20 xl:col-start-2 xl:row-span-2 xl:row-start-1"
      >
        <p className="tabular">
          <span className="text-title">{formatMoney(gpu.pricePerHour, gpu.currency)}</span>
          <span className="text-small text-ink-subtle"> an hour</span>
        </p>
        <KeyValueList
          layout="split"
          items={HOURS.map(
            (hours) =>
              [
                hours === 1 ? "1 hour" : `${hours} hours`,
                <span key={hours} className="tabular">
                  {formatMoney(gpu.pricePerHour * hours, gpu.currency)}
                </span>,
              ] as const,
          )}
        />
        {gpu.state === "free" ? (
          <RentLink gpu={gpu} toRun={toRun} block large />
        ) : (
          <p className="text-small text-ink-subtle">
            {gpu.state === "in-use"
              ? "Someone is using it now. It can be rented again when they finish."
              : "Its owner has paused it. It can be rented again when they resume it."}
          </p>
        )}
        <p className="text-caption text-ink-subtle">
          Charged by the minute, only while your job runs. Looking holds nothing: it&apos;s yours once you
          rent it.
        </p>
        <AppLink
          href={`/browse/?compare=${gpu.id}`}
          className="self-start text-small underline underline-offset-4"
        >
          Compare it with others
        </AppLink>
      </Tile>
      <div className="flex min-w-0 flex-col gap-8">
        <section aria-labelledby="laptop" className="flex flex-col gap-2">
          <SectionHeader id="laptop">The laptop it&apos;s in</SectionHeader>
          <KeyValueList divided items={facts.map((figure) => [figure.label, value(figure)] as const)} />
        </section>
        <Runs gpu={gpu} toRun={toRun} />
      </div>
    </div>
  );
}

/** What this GPU can run, each the way into renting it for that, and what it can't, with why. */
function Runs({ gpu, toRun }: { gpu: Gpu; toRun: ToRun }) {
  const catalog = useTemplates().data;
  if (!catalog) {
    return null;
  }
  const rows = offeredServices(catalog).flatMap((service) =>
    templatesOf(catalog, service.id).map((template) => ({
      template,
      service: service.id,
      runs: gpu.runs.includes(template.id),
    })),
  );
  const cannot = (template: Template) =>
    template.minVramMb > gpu.gpuMemoryMb
      ? `Needs ${gigabytes(template.minVramMb)} of GPU memory or more`
      : "Not on this GPU";
  return (
    <section aria-labelledby="runs" className="flex flex-col gap-2">
      <SectionHeader id="runs">What it can run</SectionHeader>
      <ul className="divide-y divide-hairline border-y border-hairline">
        {rows.map(({ template, service, runs }) => (
          <li
            key={template.id}
            data-runs={runs}
            className="flex min-h-11 flex-wrap items-center justify-between gap-x-4 gap-y-1 py-2 text-small"
          >
            {runs && gpu.state === "free" ? (
              <AppLink
                href={rentHref(gpu.id, { ...toRun, service, template: template.id })}
                className="font-medium underline-offset-4 hover:underline"
              >
                {template.name}
              </AppLink>
            ) : (
              <span className={runs ? "font-medium" : "text-ink-subtle"}>{template.name}</span>
            )}
            <span className="text-ink-subtle">{runs ? "Yes" : cannot(template)}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}
