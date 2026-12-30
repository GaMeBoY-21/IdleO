import { Check } from "lucide-react";
import type { ReactNode } from "react";
import type { Session } from "@/api/queries";
import { FIT_FRAME } from "@/components/shell/Layout";
import { PageTitle } from "@/components/ui/Headers";
import { Tile } from "@/components/ui/Tile";
import { headline, isMoving } from "@/features/flow/headline";
import { progressStops } from "@/features/flow/progress";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { gigabytes } from "@/lib/gpu";
import { inputLine, type InputFact } from "@/lib/inputs";
import { formatMoney } from "@/lib/money";
import { CancelAction } from "./Actions";
import { Banners } from "./Banners";
import { StillUploading } from "./StillUploading";

/**
 * From renting a GPU until the job runs (`REQUESTED`, `MATCHED`, `PROVISIONING`; web/DESIGN.md "Workspace"): "Starting on RTX
 * 4060 Laptop", the steps it really goes through, that nothing is charged until it runs, and "Cancel request". A job whose
 * laptop went away says it's looking for a similar one, at the same price or less.
 */
export function Starting({
  session,
  inputs,
  laptop,
  steps,
  request,
}: {
  session: Session;
  /** Every input, with its upload's size once read. */
  inputs: InputFact[];
  laptop: boolean;
  /** The steps tile and the request tile, under the laptop's band. */
  steps: ReactNode;
  request: ReactNode;
}) {
  const now = useNow("half-minute");
  const gpu = session.gpu ?? session.picked;
  const free = session.imageId
    ? "Nothing is charged until it runs, not even your image's download."
    : "Nothing is charged until it runs.";
  const line = isMoving(session)
    ? `At ${formatMoney(session.maxPricePerHour, session.currency)} an hour or less, from its last save.`
    : gpu
      ? `${gigabytes(gpu.vramMb)} GPU memory. ${free}`
      : free;
  const words = (
    <div className={cn("flex min-w-0 flex-col", laptop ? "flex-1" : "gap-2")} aria-live="polite">
      {/* The catalog names only a running job, which this isn't yet. */}
      <PageTitle variant={laptop ? undefined : "panel"}>
        {headline(session, { services: [], templates: [] })}
      </PageTitle>
      <p className={cn("text-ink-subtle", laptop ? "text-small" : "text-body")}>{line}</p>
    </div>
  );
  const cancel = <CancelAction session={session} laptop={laptop} />;
  if (!laptop) {
    return (
      <>
        <Tile tone="raised" className="flex flex-col gap-4">
          {words}
          <ol className="flex flex-col divide-y divide-hairline" aria-label="Progress">
            {progressStops(session, { now, inputs }).map((stop) => (
              <li
                key={stop.id}
                data-stop={stop.id}
                data-state={stop.state}
                aria-current={stop.state === "current" ? "step" : undefined}
                className="flex flex-wrap items-center gap-x-4 gap-y-1 py-2"
              >
                {stop.state === "done" ? (
                  <Check aria-hidden="true" className="size-4 shrink-0 text-live" strokeWidth={2.5} />
                ) : (
                  <span aria-hidden="true" className="flex size-4 shrink-0 items-center justify-center">
                    <span
                      className={cn(
                        "size-2 rounded-full",
                        stop.state === "current" ? "bg-live motion-safe:animate-pulse" : "bg-control",
                      )}
                    />
                  </span>
                )}
                <span className={cn("min-w-0 flex-1 text-body", stop.state === "current" && "font-medium")}>
                  {stop.title}
                </span>
                {/* Its own line for each wording: right-aligned words that grew ("Ready", then "46 MB") would move. */}
                <span
                  key={typeof stop.detail === "string" ? stop.detail : undefined}
                  className="text-small text-ink-subtle"
                >
                  {stop.detail}
                </span>
                {stop.id === "data" && inputs.length > 1 && (
                  <ul className="flex w-full flex-col gap-1 ps-8 text-small text-ink-subtle">
                    {inputs.map((input) => (
                      <li key={input.name}>{`${input.label} · ${inputLine(input)}`}</li>
                    ))}
                  </ul>
                )}
              </li>
            ))}
          </ol>
        </Tile>
        <Banners session={session} />
        <StillUploading session={session} inputs={inputs} />
        {cancel}
      </>
    );
  }
  return (
    <div className={cn(FIT_FRAME, "flex flex-col gap-4")}>
      <Banners session={session} />
      <StillUploading session={session} inputs={inputs} />
      <Tile className="flex flex-wrap items-center gap-4">
        {words}
        {cancel}
      </Tile>
      {steps}
      {request}
    </div>
  );
}
