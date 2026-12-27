import type { ReactNode } from "react";
import { FlowHeader } from "@/components/shell/AppShell";
import { FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";

/**
 * Book's frame (web/DESIGN.md "Workspace"). On a laptop, choosing a service is one column across the frame; a service's
 * questions are its steps on the left, a frame each, with "Your request" (`service`), the raised card, on the right, which
 * sticks to the top as the questions scroll. On a phone, a flow without the bars: the services under a back button, or a service's questions
 * as tiles with "Your request" held at the foot (part of `left`), its own "← All services" at the top.
 */
export function BookLayout({
  laptop,
  left,
  right,
  service = false,
}: {
  laptop: boolean;
  left: ReactNode;
  right: ReactNode;
  service?: boolean;
}) {
  // Choosing a service on a laptop: one column across the frame, the services' cards and what's free under them.
  if (laptop && !service) {
    return <div className={cn(FRAME, "flex flex-1 flex-col gap-8 pt-4 pb-12 md:pt-6")}>{left}</div>;
  }
  if (laptop) {
    return (
      <div
        className={cn(
          FRAME,
          "grid flex-1 grid-cols-1 items-start gap-x-10 gap-y-6 pt-4 pb-12 md:pt-6 xl:cols-book",
        )}
      >
        <div className="flex min-w-0 flex-col gap-8">{left}</div>
        <section aria-label="Your request" className="sticky top-20 flex min-w-0 flex-col">
          {right}
        </section>
      </div>
    );
  }
  return (
    <div className="flex flex-1 flex-col">
      {!service && <FlowHeader back="/" />}
      <div
        className={
          service
            ? "flex flex-1 flex-col gap-2 px-4 pt-4 pb-4 md:px-6"
            : "flex flex-1 flex-col gap-4 px-4 pb-8 md:px-6"
        }
      >
        {left}
      </div>
    </div>
  );
}
