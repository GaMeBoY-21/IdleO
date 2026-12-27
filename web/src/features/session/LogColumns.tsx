import type { ReactNode } from "react";

/** The laptop's log beside the GPU's panel, each scrolling on its own; with no `side`, the log alone. */
export function LogColumns({ side, children }: { side: ReactNode; children: ReactNode }) {
  return side === undefined ? (
    children
  ) : (
    <div className="workspace-panels grid cols-panels items-stretch gap-4">
      <div className="flex min-w-0 flex-col gap-4">{side}</div>
      {children}
    </div>
  );
}
