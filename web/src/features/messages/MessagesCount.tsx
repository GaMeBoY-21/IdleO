import { say } from "virtual:words";
import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef } from "react";
import { useLocation } from "wouter";
import { apiFetch } from "@/api/client";
import { followMessages } from "@/api/messages-follower";
import {
  acknowledgeDelivered,
  messageKeys,
  sayActive,
  setMessagesStream,
  setTyping,
  useMessagesStream,
  useUnreadMessages,
  type ArrivedMessage,
} from "@/api/messages";
import { useSidebarCollapsed } from "@/components/shell/sidebar-state";
import { config } from "@/config";
import { cn } from "@/lib/cn";
import { chime, chosen } from "./device";
import "./drafts";

/** More than this shows as "99+"; the server counts no higher. */
const MOST = 99;

/** An app in use says so at most this often: "Online" is within 2 minutes of it (ADR 0082). */
const ACTIVE_EVERY_MS = 60_000;

/**
 * The unread count on Messages in the sidebar (ADR 0078), loaded on its own once the first screen has painted, so the
 * shell carries only the slot for it. It keeps the person's message stream open while the app is: each event writes
 * the count and marks the conversations stale, so an open conversation shows a new message at once. While the stream
 * is down the count is read every 30 seconds instead. From here too, on every screen (ADR 0082): the app says what has
 * arrived (their second tick) and that it's in use, puts the count in the tab's title, and, where the person turned
 * them on, shows a notification or plays a sound.
 */
export default function MessagesCount() {
  const collapsed = useSidebarCollapsed();
  const client = useQueryClient();
  const { status } = useMessagesStream();
  const unread = useUnreadMessages(status === "down");
  const [, navigate] = useLocation();
  const go = useRef(navigate);
  useEffect(() => {
    go.current = navigate;
  }, [navigate]);

  useEffect(() => {
    const controller = new AbortController();
    // What each conversation's newest arrival was last time: a notification is for a new one only, and none for what
    // was already waiting when the app opened.
    let known: Map<string, string> | null = null;
    void followMessages(
      {
        open: (signal) =>
          apiFetch(
            new Request(`${config.apiUrl}/v1/messages/events`, {
              headers: { Accept: "text/event-stream" },
              signal,
            }),
          ),
        onMessages: (count, arrived) => {
          client.setQueryData(messageKeys.unread, count);
          // Only what has loaded: one that failed keeps its error and its Retry, not a skeleton again on every event.
          void client.invalidateQueries({
            queryKey: messageKeys.all,
            predicate: (query) => query.queryKey[1] !== "unread" && query.state.data !== undefined,
          });
          if (known) {
            announce(
              arrived.filter((one) => !one.muted && known?.get(one.threadId) !== one.upTo),
              (path) => go.current(path),
            );
          }
          known = new Map(arrived.map((one) => [one.threadId, one.upTo]));
          if (arrived.length > 0) {
            // A lost one is said again with the next event, which still lists it.
            void acknowledgeDelivered(arrived.map(({ threadId, upTo }) => ({ threadId, upTo }))).catch(
              () => undefined,
            );
          }
        },
        onTyping: setTyping,
        onStatus: setMessagesStream,
      },
      controller.signal,
    );
    return () => {
      controller.abort();
      setTyping([]);
    };
  }, [client]);

  useEffect(sayInUse, []);

  const count = unread.data ?? 0;
  useEffect(() => titled(count), [count]);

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

/** A sound, and in a background tab a notification naming who wrote, never what they wrote. */
function announce(fresh: ArrivedMessage[], open: (path: string) => void): void {
  const first = fresh[0];
  if (!first) {
    return;
  }
  if (chosen("sound")) {
    chime();
  }
  if (document.visibilityState === "visible" || !chosen("notify")) {
    return;
  }
  try {
    if (Notification.permission !== "granted") {
      return;
    }
    for (const one of fresh) {
      const from = one.from ? `@${one.from}` : say("Someone");
      // One for each conversation: the next replaces it, and two tabs show it once.
      const shown = new Notification(say(`${from} sent you a message`), { tag: one.threadId });
      shown.onclick = () => {
        window.focus();
        open(`/messages/?thread=${one.threadId}`);
        shown.close();
      };
    }
  } catch {
    // A browser that only notifies from a service worker, which this app has none of.
  }
}

/** Says the person is using the app, when they are: on coming to it and on touching it, at most once a minute. */
function sayInUse(): () => void {
  let last = 0;
  const tell = () => {
    if (document.visibilityState !== "visible" || Date.now() - last < ACTIVE_EVERY_MS) {
      return;
    }
    last = Date.now();
    void sayActive().catch(() => undefined);
  };
  tell();
  const events = ["pointerdown", "keydown", "focus", "visibilitychange"] as const;
  events.forEach((event) => window.addEventListener(event, tell, { passive: true }));
  return () => events.forEach((event) => window.removeEventListener(event, tell));
}

const COUNTED = /^\(\d+\+?\) /;

/** The count before the tab's title, kept there as screens set their own. */
function titled(count: number): (() => void) | undefined {
  const title = document.querySelector("title");
  if (!title) {
    return undefined;
  }
  const write = () => {
    const bare = document.title.replace(COUNTED, "");
    const wanted = count === 0 ? bare : `(${count > MOST ? `${MOST}+` : count}) ${bare}`;
    if (document.title !== wanted) {
      document.title = wanted;
    }
  };
  write();
  const observer = new MutationObserver(write);
  observer.observe(title, { childList: true, characterData: true, subtree: true });
  return () => {
    observer.disconnect();
    document.title = document.title.replace(COUNTED, "");
  };
}
