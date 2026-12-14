import { Cpu } from "lucide-react";
import type { ReactNode } from "react";
import { ApiError } from "@/api/errors";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { cn } from "@/lib/cn";
import { formatEstimate, formatMoneyRange } from "@/lib/money";
import type { QuoteState } from "./useQuote";
import { BIGGEST_MB, classGigabytes, SMALLEST_MB } from "./vram";

/** The GPU memory the quote says the booking needs, or, before it says, what the form asks for. */
export function memoryNeeded(quote: QuoteState | null, asked: number): number {
  const quoted = quote?.kind === "quoted" || quote?.kind === "none-free" ? quote.quote : null;
  return quoted?.vramNeededMb ?? asked;
}

/** Whether no GPU here could ever take it: it needs more memory than the biggest has. */
export const tooBig = (quote: QuoteState | null, asked: number) => memoryNeeded(quote, asked) > BIGGEST_MB;

/**
 * "Your GPU" (docs/design/redesign/book-finetune-laptop.html): one card, the best free GPU with the memory this job
 * needs. We match it when the renter requests, like a ride; they never choose one. It shows how many GPUs fit right
 * now, their price per hour and an estimate for the typical run, all from the quote. `quote` is null while the
 * answers can't be quoted yet. A model too big for any GPU here says so, never "No GPU free", since waiting won't help.
 */
export function GpuCard({
  quote,
  vramMb,
  typicalMinutes,
  laptop,
}: {
  quote: QuoteState | null;
  vramMb: number;
  typicalMinutes: number | null;
  laptop: boolean;
}) {
  const needed = memoryNeeded(quote, vramMb);
  // Below the smallest class every GPU fits, so the card names no size.
  let title: ReactNode = needed < SMALLEST_MB ? "Best free GPU" : `Best free ${classGigabytes(needed)} GPU`;
  let detail: ReactNode;
  let price: ReactNode = null;

  if (needed > BIGGEST_MB) {
    title = `Your model needs about ${classGigabytes(needed)} of GPU memory.`;
    detail = `The biggest GPUs on IdleO have ${classGigabytes(BIGGEST_MB)}.`;
  } else if (quote === null) {
    detail = "Answer the questions to see the price";
  } else if (quote.kind === "none-free") {
    title = "No GPU is free right now";
    detail = "Checked every 15 s";
  } else if (quote.kind === "error") {
    detail =
      quote.error instanceof ApiError && quote.error.type === "/problems/validation-failed"
        ? "Check your answers to see the price"
        : "We couldn't get a price. Trying again…";
  } else if (quote.kind === "loading") {
    detail = <SkeletonLine size={laptop ? "small" : "caption"} width="w-3/4" />;
    // The estimate's line and the price's under it, as they'll load.
    price = (
      <>
        <SkeletonLine size={laptop ? "card" : "body"} width="w-16" />
        <SkeletonLine size={laptop ? "small" : "caption"} width="w-24" />
      </>
    );
  } else {
    const { hostsFitNow, pricePerHour: range } = quote.quote;
    // One short line, as its skeleton is: beside the price it has about 180 px, and a second line would move the
    // card and the button under it once the quote arrives.
    detail = `${hostsFitNow} free now`;
    if (range) {
      const perHour = formatMoneyRange(range.min, range.max);
      const estimate =
        typicalMinutes === null
          ? null
          : formatEstimate(range.min * typicalMinutes, range.max * typicalMinutes, 60);
      price = (
        <>
          <span className={laptop ? "text-card font-semibold" : "text-body font-semibold"}>
            {estimate ?? perHour}
          </span>
          <span className="text-ink-subtle">{estimate === null ? "an hour" : `${perHour}/h`}</span>
        </>
      );
    }
  }

  const free = quote?.kind === "quoted" && needed <= BIGGEST_MB;
  return (
    <div
      data-testid="gpu-card"
      data-state={needed > BIGGEST_MB ? "too-big" : (quote?.kind ?? "unquoted")}
      className="flex items-center gap-4 rounded-control border border-hairline bg-surface-1 p-4"
    >
      <span
        aria-hidden="true"
        className={cn(
          "flex size-10 shrink-0 items-center justify-center rounded-control border border-hairline",
          free ? "bg-surface-2 text-ink" : "bg-surface-2 text-ink-subtle",
        )}
      >
        <Cpu className="size-5" strokeWidth={1.75} />
      </span>
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <p className={cn("font-semibold", laptop ? "text-card" : "text-body")}>{title}</p>
        <div className={cn("text-ink-subtle tabular", laptop ? "text-small" : "text-caption")}>{detail}</div>
      </div>
      {price && (
        <div
          className={cn(
            "flex shrink-0 flex-col items-end gap-1 tabular",
            laptop ? "w-price text-small" : "w-24 text-caption",
          )}
        >
          {price}
        </div>
      )}
    </div>
  );
}
