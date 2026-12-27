import type { ReactNode } from "react";
import { FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";

/**
 * Renting's frame (web/DESIGN.md "Workspace"). On a laptop, what to run and its questions on the left, a frame each, and the
 * GPU with its price on the right, which sticks to the top as the questions scroll; one column where there's no GPU to show.
 * On a phone, one column without the bars, the GPU and Rent held at the foot (part of `left`).
 */
export function RentLayout({ laptop, left, right }: { laptop: boolean; left: ReactNode; right: ReactNode }) {
  if (!laptop) {
    return <div className="flex flex-1 flex-col gap-4 px-4 pt-4 pb-4 md:px-6">{left}</div>;
  }
  if (right === null) {
    return <div className={cn(FRAME, "flex flex-1 flex-col gap-6 pt-4 pb-12 md:pt-6")}>{left}</div>;
  }
  return (
    <div
      className={cn(
        FRAME,
        "grid flex-1 grid-cols-1 items-start gap-x-10 gap-y-6 pt-4 pb-12 md:pt-6 xl:cols-book",
      )}
    >
      <div className="flex min-w-0 flex-col gap-8">{left}</div>
      <section aria-label="Your GPU" className="sticky top-20 flex min-w-0 flex-col">
        {right}
      </section>
    </div>
  );
}
