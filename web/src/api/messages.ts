import {
  useInfiniteQuery,
  useMutation,
  useQuery,
  useQueryClient,
  type InfiniteData,
  type QueryClient,
} from "@tanstack/react-query";
import { useSyncExternalStore } from "react";
import { api, data } from "./client";
import type { components } from "./schema.gen";

export type MessageThread = components["schemas"]["MessageThread"];
export type ThreadMessage = components["schemas"]["ThreadMessage"];
export type ThreadMessagesPage = components["schemas"]["ThreadMessages"];
export type MessageThreadList = components["schemas"]["MessageThreadList"];
export type ReportReason = components["schemas"]["ReportMessagesRequest"]["reason"];

/** The longest message, in characters as people count them (ADR 0078). */
export const LONGEST = 2000;

export const THREADS_PAGE = 30;
export const MESSAGES_PAGE = 50;

export const messageKeys = {
  all: ["messages"] as const,
  threads: ["messages", "threads"] as const,
  thread: (id: string) => ["messages", "thread", id] as const,
  lines: (id: string) => ["messages", "lines", id] as const,
  session: (id: string) => ["messages", "session", id] as const,
  unread: ["messages", "unread"] as const,
};

/** The person's conversations, the most recently active first, a page at a time. */
export function useThreads(enabled = true) {
  return useInfiniteQuery({
    queryKey: messageKeys.threads,
    enabled,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/messages/threads", {
          params: { query: { limit: THREADS_PAGE, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
    staleTime: 10_000,
  });
}

export const threadsOf = (pages: InfiniteData<MessageThreadList> | undefined): MessageThread[] =>
  pages?.pages.flatMap((page) => page.threads) ?? [];

/** One conversation, with the sessions between them. */
export function useThread(id: string | null) {
  return useQuery({
    queryKey: messageKeys.thread(id ?? ""),
    enabled: id !== null,
    queryFn: () => data(api.GET("/v1/messages/threads/{id}", { params: { path: { id: id ?? "" } } })),
    staleTime: 10_000,
  });
}

/** A conversation's messages, newest first, a page at a time; older pages load as the person scrolls up. */
export function useThreadLines(id: string | null) {
  return useInfiniteQuery({
    queryKey: messageKeys.lines(id ?? ""),
    enabled: id !== null,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/messages/threads/{id}/messages", {
          params: {
            path: { id: id ?? "" },
            query: { limit: MESSAGES_PAGE, ...(pageParam ? { before: pageParam } : {}) },
          },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
    staleTime: 5_000,
  });
}

/** Every message loaded so far, oldest first: the order a conversation reads in. */
export const linesOf = (pages: InfiniteData<ThreadMessagesPage> | undefined): ThreadMessage[] =>
  (pages?.pages.flatMap((page) => page.messages) ?? []).slice().reverse();

/** The conversation a session belongs to; none (404) until the session has really run. */
export function useSessionThread(sessionId: string | null, enabled = true) {
  return useQuery({
    queryKey: messageKeys.session(sessionId ?? ""),
    enabled: enabled && sessionId !== null,
    queryFn: () =>
      data(
        api.GET("/v1/messages/sessions/{sessionId}", { params: { path: { sessionId: sessionId ?? "" } } }),
      ),
    retry: false,
    staleTime: 30_000,
  });
}

/**
 * How many messages wait in all the person's conversations, up to 99: the nav's count. The stream writes it; it's asked
 * for, every 30 seconds, only while the stream is down (`poll`).
 */
export function useUnreadMessages(poll: boolean) {
  return useQuery({
    queryKey: messageKeys.unread,
    enabled: poll,
    queryFn: async () => (await data(api.GET("/v1/messages/unread"))).unread,
    refetchInterval: poll ? 30_000 : false,
    retry: false,
    staleTime: 30_000,
  });
}

/** Everything about messages is read again: the stream said something changed. */
export function refreshMessages(client: QueryClient): void {
  void client.invalidateQueries({ queryKey: messageKeys.all });
}

export interface Outgoing {
  body: string;
  sessionId?: string | undefined;
  /** One key for a message however often it's tried, so a retry never sends it twice. */
  key: string;
}

/** Sends a message; on an answer, the conversation and the list are read again. */
export function useSendMessage(threadId: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: ({ body, sessionId, key }: Outgoing) =>
      data(
        api.POST("/v1/messages/threads/{id}/messages", {
          params: { path: { id: threadId }, header: { "Idempotency-Key": key } },
          body: sessionId ? { body, sessionId } : { body },
        }),
      ),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: messageKeys.lines(threadId) });
      void client.invalidateQueries({ queryKey: messageKeys.threads });
    },
  });
}

/** Marks the conversation read up to a message; the counts are read again after. */
export function useMarkThreadRead(threadId: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (upTo: string) =>
      data(
        api.POST("/v1/messages/threads/{id}/read", { params: { path: { id: threadId } }, body: { upTo } }),
      ),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: messageKeys.unread });
      void client.invalidateQueries({ queryKey: messageKeys.threads });
    },
  });
}

/** Blocks them, or takes the person's own block away; the server answers with the conversation as it is now. */
export function useBlock(threadId: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (block: boolean) =>
      data(
        block
          ? api.PUT("/v1/messages/threads/{id}/block", { params: { path: { id: threadId } } })
          : api.DELETE("/v1/messages/threads/{id}/block", { params: { path: { id: threadId } } }),
      ),
    onSuccess: (thread) => {
      client.setQueryData(messageKeys.thread(threadId), thread);
      void client.invalidateQueries({ queryKey: messageKeys.threads });
    },
  });
}

export interface MessageReport {
  reason: ReportReason;
  messageId?: string | undefined;
  details?: string | undefined;
  key: string;
}

/** Reports the conversation, or one of their messages in it, to Trust & Safety. */
export function useReportMessages(threadId: string) {
  return useMutation({
    mutationFn: ({ reason, messageId, details, key }: MessageReport) =>
      data(
        api.POST("/v1/messages/threads/{id}/reports", {
          params: { path: { id: threadId }, header: { "Idempotency-Key": key } },
          body: {
            reason,
            ...(messageId ? { messageId } : {}),
            ...(details ? { details } : {}),
          },
        }),
      ),
  });
}

/**
 * How the live stream stands, for the screen's "reconnecting…" line: `live`, or `down` while it's being reopened. The
 * nav's count keeps the stream (MessagesCount.tsx); the screen only reads how it stands.
 */
export type MessagesStream = "connecting" | "live" | "down";

let stream: { status: MessagesStream; since: number } = { status: "connecting", since: 0 };
const listeners = new Set<() => void>();

export function setMessagesStream(status: MessagesStream, now = Date.now()): void {
  if (status === stream.status) {
    return;
  }
  stream = { status, since: now };
  listeners.forEach((listener) => listener());
}

export function useMessagesStream(): { status: MessagesStream; since: number } {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => stream,
    () => stream,
  );
}
