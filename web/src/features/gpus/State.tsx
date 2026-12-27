import type { Gpu } from "@/api/gpus";
import { cn } from "@/lib/cn";
import { stateWords } from "./figures";

/** "Free now", quietly: a live dot and words, so it never rests on colour alone. */
export function FreeState({ gpu, className }: { gpu: Gpu; className?: string }) {
  return (
    <span
      data-state={gpu.state}
      className={cn("inline-flex items-center gap-2 text-small whitespace-nowrap text-ink-subtle", className)}
    >
      <span
        aria-hidden="true"
        className={cn("size-1.5 rounded-full", gpu.state === "free" ? "bg-live" : "bg-control")}
      />
      {stateWords(gpu)}
    </span>
  );
}
