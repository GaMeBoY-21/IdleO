import { Check } from "lucide-react";
import type { ReactNode } from "react";
import { cn } from "@/lib/cn";

/**
 * One of a booking's three steps (web/DESIGN.md "Workspace"): what to run, your files, then budget and confirm. Its number
 * turns into a check once everything in it is given; its questions are in one frame under it, a hairline between two.
 */
export function FlowGroup({
  id,
  number,
  title,
  done,
  children,
  foot,
}: {
  id: string;
  number: number;
  title: string;
  done: boolean;
  children: ReactNode;
  /** Under the frame, on its own: a phone's "Your request". */
  foot?: ReactNode;
}) {
  return (
    <section aria-labelledby={id} className="flex flex-col gap-2">
      <h2 id={id} className="flex items-center gap-2 text-section">
        <span
          aria-hidden="true"
          className={cn(
            "flex size-5 shrink-0 items-center justify-center rounded-full text-caption font-medium",
            done ? "bg-ink text-canvas" : "border border-ink text-ink",
          )}
        >
          {done ? <Check className="size-3" strokeWidth={3} /> : number}
        </span>
        {title}
        <span className="sr-only">{done ? ", done" : ""}</span>
      </h2>
      <div className="stack">{children}</div>
      {foot}
    </section>
  );
}
