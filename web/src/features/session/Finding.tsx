import { Check } from "lucide-react";
import type { ReactNode } from "react";
import { PageTitle } from "@/components/ui/Headers";
import type { Session } from "@/api/queries";
import { Tile, TileLabel } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { gigabytes, gpuName, withArticle } from "@/lib/gpu";
import { downloadLine } from "@/lib/images";
import { inputLine, type InputFact } from "@/lib/inputs";
import { CancelAction } from "./Actions";
import { FIT_FRAME } from "@/components/shell/Layout";
import { Banners } from "./Banners";

/**
 * While we find its GPU (`REQUESTED`, `MATCHED`) and once one is found (`PROVISIONING`), like a ride app finding a
 * driver (web/DESIGN.md "The session screen"): one big raised card with the ring, large and slowly breathing (still under
 * reduced motion), and a small card for what was asked for and what's done, that nothing is charged until it
 * runs, and "Cancel request". On a laptop it's one band with a small ring, the words and "Cancel request", and the steps and
 * the request under it.
 */
export function Finding({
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
  const found = session.state === "PROVISIONING" ? session.gpu : null;
  const gpu = found ? `${gpuName(found.model)} · ${gigabytes(found.vramMb)}` : null;
  const starting = found && (session.imageDownload ? downloadLine(session.imageDownload) : "Starting…");
  const words = (
    <div className={cn("flex min-w-0 flex-col", laptop ? "flex-1" : "gap-2")} aria-live="polite">
      <PageTitle variant={laptop ? undefined : "panel"}>{found ? "GPU found" : "Finding your GPU"}</PageTitle>
      <p className={cn("text-ink-subtle", laptop ? "text-small" : "text-body")}>
        {gpu ?? "Asking the best free GPU for this job."}
        {laptop && starting && <span className="text-ink"> · {starting}</span>}
      </p>
      {/* Always there on a phone, so nothing moves when a GPU is found. */}
      {!laptop && <p className="min-h-6 text-body font-semibold">{starting}</p>}
    </div>
  );
  const state = (
    <Tile tone="raised" className="flex flex-col items-center justify-center gap-6 px-6 py-10 text-center">
      <FindingRing />
      {words}
    </Tile>
  );
  const asked = (
    <Tile className="flex flex-col gap-2">
      <TileLabel>What you asked for</TileLabel>
      <ul className="flex w-full flex-col gap-2 text-start">
        {inputs.map((input) => (
          <Row key={input.name} done>
            {`${input.label} · ${inputLine(input)}`}
          </Row>
        ))}
        {found && <Row done>{`Found ${withArticle(gpuName(found.model))}`}</Row>}
        <Row done={false}>
          {session.imageId
            ? "Nothing is charged until it runs, not even your image's download"
            : "Nothing is charged until it runs"}
        </Row>
      </ul>
    </Tile>
  );
  const cancel = <CancelAction session={session} laptop={laptop} />;
  if (!laptop) {
    return (
      <>
        {state}
        <Banners session={session} />
        {asked}
        {cancel}
      </>
    );
  }
  return (
    <div className={cn(FIT_FRAME, "flex flex-col gap-4")}>
      <Banners session={session} />
      <Tile className="flex flex-wrap items-center gap-x-4 gap-y-4">
        <Ring className="size-8 shrink-0" />
        {words}
        {cancel}
      </Tile>
      {steps}
      {request}
    </div>
  );
}

function Row({ done, children }: { done: boolean; children: ReactNode }) {
  return (
    <li className="flex items-center gap-2 rounded-control bg-surface-2 px-4 py-4">
      {done ? (
        <Check aria-hidden="true" className="size-5 shrink-0 text-live" strokeWidth={2.5} />
      ) : (
        <span aria-hidden="true" className="flex size-5 shrink-0 items-center justify-center">
          <span className="size-3 rounded-full bg-ink" />
        </span>
      )}
      <span className="min-w-0 flex-1 text-body break-words">{children}</span>
    </li>
  );
}

/** The ring (src/brand/Wordmark.tsx's), large, in volt on the raised card, on a disc with two soft halos. */
export function FindingRing() {
  return (
    <div aria-hidden="true" className="rounded-full bg-surface-2 p-6">
      <div className="rounded-full bg-surface-3 p-6">
        <div className="flex size-finding items-center justify-center rounded-full bg-surface-3">
          <Ring className="size-finding-ring" />
        </div>
      </div>
    </div>
  );
}

function Ring({ className }: { className: string }) {
  return (
    <svg aria-hidden="true" viewBox="0 0 22 22" className={cn("motion-safe:animate-breathe", className)}>
      <circle
        cx="11"
        cy="11"
        r="7.5"
        fill="none"
        className="stroke-volt"
        strokeWidth="2.6"
        strokeDasharray="40 7"
        transform="rotate(-68 11 11)"
      />
    </svg>
  );
}
