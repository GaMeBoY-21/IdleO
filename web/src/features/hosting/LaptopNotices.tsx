import { AlertTriangle } from "lucide-react";
import type { ReactNode } from "react";
import type { Host } from "@/api/hosting";
import { checkTitles } from "@/lib/laptop-checks";

/** What holds this laptop back from jobs that only its owner can put right (ADR 0107). Nothing while all is well. */
export function LaptopNotices({ host }: { host: Host }) {
  return (
    <>
      {host.failedChecks.length > 0 && (
        <Notice testId="failed-checks">
          No new jobs until these pass: {checkTitles(host.failedChecks)}. Open IdleO on the laptop: it says
          what to do.
        </Notice>
      )}
      {host.restartPending && (
        <Notice testId="restart-pending">
          Windows is waiting to restart it for an update. Until you restart, it takes only jobs that end
          before Windows may restart.
        </Notice>
      )}
    </>
  );
}

function Notice({ testId, children }: { testId: string; children: ReactNode }) {
  return (
    <p className="flex max-w-prose gap-2 text-small" data-testid={testId}>
      <AlertTriangle aria-hidden="true" className="mt-px size-4 shrink-0 text-warning" strokeWidth={1.75} />
      <span>{children}</span>
    </p>
  );
}
