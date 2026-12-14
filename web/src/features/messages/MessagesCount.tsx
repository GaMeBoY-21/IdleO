import { useQueryClient } from "@tanstack/react-query";
import { useEffect } from "react";
import { apiFetch } from "@/api/client";
import { followMessages } from "@/api/messages-follower";
import { messageKeys, setMessagesStream, useMessagesStream, useUnreadMessages } from "@/api/messages";
import { useSidebarCollapsed } from "@/components/shell/sidebar-state";
import { config } from "@/config";
import { cn } from "@/lib/cn";

/** More than this shows as "99+"; the server counts no higher. */
const MOST = 99;

/**
 * The unread count on Messages in the sidebar (ADR 0078), loaded on its own once the first screen has painted, so the
 * shell carries only the slot for it. It keeps the person's message stream open while the app is: each event writes
 * the count and marks the conversations stale, so an open conversation shows a new message at once. While the stream
 * is down the count is read every 30 seconds instead.
 */
export default function MessagesCount() {
  const collapsed = useSidebarCollapsed();
  const client = useQueryClient();
  const { status } = useMessagesStream();
  const unread = useUnreadMessages(status === "down");

  useEffect(() => {
    const controller = new AbortController();
    void followMessages(
      {
        open: (signal) =>
          apiFetch(
            new Request(`${config.apiUrl}/v1/messages/events`, {
              headers: { Accept: "text/event-stream" },
              signal,
            }),
          ),
        onUnread: (count) => {
          client.setQueryData(messageKeys.unread, count);
          // Only what has loaded: one that failed keeps its error and its Retry, not a skeleton again on every event.
          void client.invalidateQueries({
            queryKey: messageKeys.all,
            predicate: (query) => query.queryKey[1] !== "unread" && query.state.data !== undefined,
          });
        },
        onStatus: setMessagesStream,
      },
      controller.signal,
    );
    return () => controller.abort();
  }, [client]);

  const count = unread.data ?? 0;
  if (count === 0) {
    return null;
  }
  const shown = count > MOST ? `${MOST}+` : String(count);
  return (
    <span
      aria-label={`${shown} unread`}
      className={cn(
        "flex h-4 min-w-4 items-center justify-center rounded-full bg-ink px-1 text-caption font-medium text-canvas tabular",
        collapsed ? "absolute top-1 end-1" : "ms-auto",
      )}
    >
      {shown}
    </span>
  );
}
