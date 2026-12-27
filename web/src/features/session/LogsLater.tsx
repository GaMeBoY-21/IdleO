import { LogColumns } from "./LogColumns";
import { ScrollText } from "lucide-react";
import { lazy, Suspense, type ReactNode } from "react";
import { cn } from "@/lib/cn";
import { Tile } from "@/components/ui/Tile";
import { useAfterPaint } from "@/lib/after-first-screen";

const Logs = lazy(() => import("./Logs").then((module) => ({ default: module.Logs })));

/**
 * A session's logs, whose code (the log panel and its reader) is fetched only once the screen has painted, so the
 * session's own figures never wait for it (web/README.md "The budgets"). Until then, the panel or the phone's row
 * is there at its own size, so nothing moves when the logs arrive. On a laptop the log is the right column of a pair of
 * panels, and `side` (the GPU's panel) the left one, over the loss chart the log may add; without a `side` (a session that ended)
 * the log is a panel of its own.
 */
export function LogsLater({
  id,
  settled,
  laptop,
  side,
}: {
  id: string;
  settled: boolean;
  laptop: boolean;
  side?: ReactNode;
}) {
  const painted = useAfterPaint();
  const placeholder = laptop ? (
    <LogColumns side={side}>
      <Tile as="section" size="flush" aria-label="Logs" className="log-tile">
        <div className="flex flex-col gap-2 px-4 py-2">
          <h2 className="text-section">Logs</h2>
          {["w-2/3", "w-1/2", "w-3/4"].map((width) => (
            <span key={width} aria-hidden="true" className={cn("skeleton h-3 rounded-full", width)} />
          ))}
        </div>
      </Tile>
    </LogColumns>
  ) : (
    <div className="flex min-h-14 items-center gap-2 rounded-card border border-hairline bg-surface-1 px-4 py-4 text-body">
      <ScrollText aria-hidden="true" className="size-5 shrink-0" strokeWidth={1.75} />
      <span className="font-semibold">Logs</span>
    </div>
  );
  return painted ? (
    <Suspense fallback={placeholder}>
      <Logs id={id} settled={settled} laptop={laptop} side={side} />
    </Suspense>
  ) : (
    placeholder
  );
}
