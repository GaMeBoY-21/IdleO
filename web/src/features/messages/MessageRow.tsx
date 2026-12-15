import { ChevronRight, MessageSquare } from "lucide-react";
import type { ReactNode } from "react";
import { Link } from "wouter";
import { useSessionThread } from "@/api/messages";
import { gpuName, otherName } from "./rules";

const ROW =
  "tile-motion flex min-h-18 w-full items-center gap-4 rounded-card border border-hairline bg-surface-1 px-4 py-4 text-start";

/**
 * "Message the host" on a renter's session, "Message the renter" on a host's (ADR 0078): a row that opens the pair's
 * conversation with this session attached to what's written next. Shown only once the conversation exists, which is
 * once the session has really run; nothing for one that never started.
 */
export function MessageRow({
  sessionId,
  to,
  enabled,
}: {
  sessionId: string;
  to: "host" | "renter";
  enabled: boolean;
}) {
  const thread = useSessionThread(sessionId, enabled);
  if (!thread.data) {
    // As tall as the row while the conversation is asked for, so what's under it stays put when it arrives.
    return thread.isError ? null : (
      <div className={`${ROW} invisible`} aria-hidden="true">
        <Lines title={"\u00a0"} about={"\u00a0"} />
      </div>
    );
  }
  const gpu = gpuName(thread.data.gpu);
  return (
    <Link
      href={`/messages/?thread=${thread.data.id}&session=${sessionId}`}
      className={ROW}
      data-testid="message-other"
    >
      <Lines
        title={to === "host" ? "Message the host" : "Message the renter"}
        about={
          <>
            <span translate="no">{otherName(thread.data)}</span>
            {gpu && <span> · {gpu}</span>}
            {thread.data.unread > 0 && <span> · {thread.data.unread} unread</span>}
          </>
        }
      />
    </Link>
  );
}

function Lines({ title, about }: { title: string; about: ReactNode }) {
  return (
    <>
      <MessageSquare aria-hidden="true" className="size-5 shrink-0" strokeWidth={1.75} />
      <span className="flex min-w-0 flex-1 flex-col gap-1">
        <span className="text-body font-semibold">{title}</span>
        <span className="truncate text-small text-ink-subtle">{about}</span>
      </span>
      <ChevronRight aria-hidden="true" className="size-5 shrink-0" strokeWidth={2} />
    </>
  );
}
