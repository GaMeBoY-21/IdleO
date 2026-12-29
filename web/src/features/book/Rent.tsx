import { lazy, Suspense, use, useEffect, type ReactNode } from "react";
import { useLocation, useSearch } from "wouter";
import { notOnline, useGpu, type Gpu } from "@/api/gpus";
import { useTemplates, type Template } from "@/api/queries";
import { Skeleton } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { afterFirstScreen, useAfterPaint } from "@/lib/after-first-screen";
import { offeredServices, serviceOf, templatesOf } from "@/lib/catalog";
import { gigabytes, gpuName } from "@/lib/gpu";
import { gpusHref, rentHref, type ToRun } from "@/lib/gpu-links";
import { useLaptop } from "@/lib/media";
import { useTitle } from "@/lib/title";
import { BeforeYouSend } from "./BeforeYouSend";
import { FlowGroup } from "./FlowGroup";
import { RentLayout } from "./RentLayout";
import { OtherGpus } from "./OtherGpus";
import { PickedGpu } from "./PickedGpu";
import { RentHeader } from "./RentHeader";
import { TemplateChoice } from "./WhatToRun";

const loadForm = () => import("./Prepared");
const Prepared = lazy(() => loadForm().then((module) => ({ default: module.Prepared })));

/**
 * Renting one GPU (web/DESIGN.md "Workspace", ADR 0087): `/start/?gpu=<listing>`. The GPU stays in view with its price, read
 * again every ten seconds; beside it what to run (only what it can), the files, the budget and Rent. `&service=` and
 * `&template=` say what to run already, and `&from=<session>` starts from an earlier one. Another GPU is another `gpu=`: the
 * answers and the files stay. The form is a chunk of its own, fetched once the first screen has loaded.
 */
export function Rent() {
  useTitle("Rent a GPU");
  const search = new URLSearchParams(useSearch());
  const [, navigate] = useLocation();
  const id = search.get("gpu");
  const from = search.get("from");
  const templates = useTemplates();
  const gpu = useGpu(id);
  const laptop = useLaptop();
  useEffect(() => afterFirstScreen(() => void loadForm()), []);

  const catalog = templates.data;
  const serviceId =
    search.get("service") ??
    (catalog && search.get("template") ? serviceOf(catalog, search.get("template")!)?.id : null);
  const service = catalog?.services.find((s) => s.id === serviceId);
  const inService = catalog && service ? templatesOf(catalog, service.id) : [];
  const template =
    search.get("template") === null
      ? inService.length === 1
        ? inService[0]
        : undefined
      : inService.find((t) => t.id === search.get("template"));
  const toRun: ToRun = { service: service?.id, template: template?.id, from };
  const painted = useAfterPaint(template !== undefined && gpu.data !== undefined);

  // Renting starts from a GPU someone picked.
  useEffect(() => {
    if (id === null) {
      navigate(gpusHref({ service: search.get("service"), template: search.get("template"), from }), {
        replace: true,
      });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, when the address has none
  }, [id]);

  const offline = notOnline(gpu.error);
  if (!gpu.data || !catalog || id === null) {
    const failed = gpu.isError ? gpu : templates.isError ? templates : null;
    return (
      <RentLayout
        laptop={laptop}
        right={null}
        left={
          offline ? (
            <>
              <RentHeader title="This GPU isn't online any more" toRun={toRun} />
              <p className="text-body text-ink-muted">
                Its owner closed the laptop or paused it. Nothing was rented, and what you filled in is kept.
              </p>
              <OtherGpus template={template} minMb={template?.minVramMb ?? 0} not={id} toRun={toRun} />
            </>
          ) : failed ? (
            <>
              <RentHeader title="Rent a GPU" toRun={toRun} />
              <ErrorState
                error={failed.error}
                what="this GPU"
                onRetry={() => void failed.refetch()}
                retrying={failed.isFetching}
              />
            </>
          ) : (
            <>
              <RentHeader title="Rent a GPU" toRun={toRun} />
              {/* The words about who could look at the job are the largest on a phone, and wait for nothing: they're
                  here before anything has answered, when the address says what's wanted. By the address alone, so an
                  answer arriving never adds them or takes them away, which would move what's under them. */}
              {(search.has("template") || search.has("service")) && <WhatToRunFrame />}
              <StepsSkeleton count={2} />
            </>
          )
        }
      />
    );
  }

  const picked = gpu.data;
  const title = `Rent ${gpuName(picked.model)}`;
  if (!service || !template) {
    return (
      <RentLayout
        laptop={laptop}
        right={<Beside gpu={picked} toRun={toRun} />}
        left={
          <>
            <RentHeader title={title} toRun={toRun} />
            {!laptop && <Beside gpu={picked} toRun={toRun} />}
            <WhatFirst
              gpu={picked}
              templates={(service ? [service] : offeredServices(catalog)).flatMap((each) =>
                templatesOf(catalog, each.id),
              )}
              onPick={(chosen) =>
                navigate(rentHref(picked.id, { service: chosen.service, template: chosen.id, from }))
              }
            />
          </>
        }
      />
    );
  }

  const change = (
    <TemplateChoice
      templates={offeredServices(catalog)
        .flatMap((each) => templatesOf(catalog, each.id))
        .filter((each) => picked.runs.includes(each.id) || each.id === template.id)}
      selected={template.id}
      onPick={(chosen) =>
        navigate(rentHref(picked.id, { service: serviceOf(catalog, chosen)?.id, template: chosen }), {
          replace: true,
        })
      }
    />
  );
  const fallback = (
    <RentLayout
      laptop={laptop}
      right={<Beside gpu={picked} toRun={toRun} />}
      left={
        <>
          {/* What the form will show first, already here as it draws it: the form's code arrives after (its own chunk). */}
          <RentHeader title={title} toRun={toRun} />
          <WhatToRunFrame>{change}</WhatToRunFrame>
          <StepsSkeleton count={template.inputs.length + template.questions.length} />
        </>
      }
    />
  );
  // The form's code (its own chunk) is asked for once the frame has painted, so the first paint never waits on a
  // second round of requests (web/README.md "The budgets"). Until then the frame is the fallback of the same
  // Suspense the form will use, so it's drawn once and stays put, not drawn again.
  return (
    <Suspense fallback={fallback}>
      {!painted ? (
        <Waiting />
      ) : (
        <Prepared
          key={template.id}
          template={template}
          from={from}
          fallback={fallback}
          laptop={laptop}
          gpu={picked}
          offline={offline}
          toRun={toRun}
          title={title}
          choice={change}
        />
      )}
    </Suspense>
  );
}

/** Step 1 before the form is here: the words shown before anything is sent, then the choice once it's known. */
function WhatToRunFrame({ children }: { children?: ReactNode }) {
  return (
    <FlowGroup id="step-what" number={1} title="What to run" done={false}>
      <BeforeYouSend />
      {children}
    </FlowGroup>
  );
}

function Beside({ gpu, toRun }: { gpu: Gpu; toRun: ToRun }) {
  return (
    <Tile as="div">
      <PickedGpu gpu={gpu} price={gpu.pricePerHour} toRun={toRun} />
    </Tile>
  );
}

/** With nothing chosen to run yet: what this GPU can run, and, quietly, what it can't and why. */
function WhatFirst({
  gpu,
  templates,
  onPick,
}: {
  gpu: Gpu;
  templates: Template[];
  onPick: (template: Template) => void;
}) {
  const can = templates.filter((template) => gpu.runs.includes(template.id));
  const cannot = templates.filter((template) => !gpu.runs.includes(template.id));
  return (
    <section aria-labelledby="what" className="flex flex-col gap-4">
      <h2 id="what" className="text-section">
        What do you want to run?
      </h2>
      {can.length > 0 ? (
        <div className="stack">
          <TemplateChoice
            templates={can}
            selected={null}
            onPick={(id) => onPick(can.find((template) => template.id === id)!)}
          />
        </div>
      ) : (
        <EmptyState panel title="Nothing can run on this GPU just now" />
      )}
      {cannot.map((template) => (
        <p key={template.id} className="text-small text-ink-subtle" data-cannot={template.id}>
          {template.name}:{" "}
          {template.minVramMb > gpu.gpuMemoryMb
            ? `needs ${gigabytes(template.minVramMb)} of GPU memory or more.`
            : "can't run on this GPU."}
        </p>
      ))}
    </section>
  );
}

/** Holds its Suspense on its fallback until the frame has painted (it never resolves; it's swapped for the form). */
const NEVER = new Promise<never>(() => undefined);
function Waiting(): never {
  return use(NEVER);
}

function StepsSkeleton({ count }: { count: number }): ReactNode {
  return (
    <div role="status" aria-label="Loading" data-testid="loading" className="flex flex-col gap-2 md:gap-4">
      {Array.from({ length: Math.max(1, count) }, (_, key) => (
        <Skeleton key={key} tile className="h-24 w-full" />
      ))}
    </div>
  );
}
