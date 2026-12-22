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
import { ApiError } from "./errors";
import type { components } from "./schema.gen";

export type MessageThread = components["schemas"]["MessageThread"];
export type ThreadMessage = components["schemas"]["ThreadMessage"];
export type ThreadMessagesPage = components["schemas"]["ThreadMessages"];
export type MessageThreadList = components["schemas"]["MessageThreadList"];
export type ReportReason = components["schemas"]["ReportMessagesRequest"]["reason"];
export type QuotedMessage = components["schemas"]["QuotedMessage"];
export type MessagePreferences = components["schemas"]["MessagePreferences"];
export type ConversationSettings = components["schemas"]["ConversationSettingsRequest"];
export type ArrivedMessage = components["schemas"]["ArrivedMessage"];
export type Reaction = components["schemas"]["ReactRequest"]["emoji"];

/** The reactions there are, in the order they're offered; the server takes no other (ADR 0082). */
export const REACTIONS: readonly Reaction[] = ["👍", "❤️", "😂", "😮", "🙏", "✅"];

/**
 * A message refused for holding contact details, with the part of it to take out. Kept here, not in ApiError, so the
 * app's first load doesn't carry it.
 */
export class PartRefused extends ApiError {
  readonly part: string;

  constructor(of: ApiError, part: string) {
    super(of.status, of.type, of.title, of.detail, of.errors);
    this.part = part;
  }
}

async function checked<T>(result: Promise<{ data?: T; error?: unknown; response: Response }>): Promise<T> {
  const answer = await result;
  const part = (answer.error as { part?: unknown } | undefined)?.part;
  if (typeof part === "string") {
    throw new PartRefused(ApiError.of(answer.response.status, answer.error), part);
  }
  return data(Promise.resolve(answer));
}

/** A call that answers with nothing: its refusal is thrown like any other. */
async function done(result: Promise<{ error?: unknown; response: Response }>): Promise<void> {
  const { error, response } = await result;
  if (!response.ok) {
    throw ApiError.of(response.status, error);
  }
}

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
  preferences: ["messages", "preferences"] as const,
};

/** The person's conversations, the pinned and then the most recently active first; or the archived ones. */
export function useThreads(archived = false, enabled = true) {
  return useInfiniteQuery({
    queryKey: [...messageKeys.threads, archived],
    enabled,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/messages/threads", {
          params: {
            query: { limit: THREADS_PAGE, archived, ...(pageParam ? { cursor: pageParam } : {}) },
          },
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
    // Whether the other side is here isn't pushed: an open conversation asks again.
    refetchInterval: 30_000,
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
  /** The message being replied to. */
  replyTo?: string | undefined;
  /** One key for a message however often it's tried, so a retry never sends it twice. */
  key: string;
}

/** Sends a message; on an answer, the conversation and the list are read again. */
export function useSendMessage(threadId: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: ({ body, sessionId, replyTo, key }: Outgoing) =>
      checked(
        api.POST("/v1/messages/threads/{id}/messages", {
          params: { path: { id: threadId }, header: { "Idempotency-Key": key } },
          body: { body, ...(sessionId ? { sessionId } : {}), ...(replyTo ? { replyTo } : {}) },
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
      done(
        api.POST("/v1/messages/threads/{id}/read", { params: { path: { id: threadId } }, body: { upTo } }),
      ),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: messageKeys.thread(threadId) });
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

/** What's done to a message already there; the conversation and the list are read again after. */
export function useMessageActions(threadId: string) {
  const client = useQueryClient();
  const path = (messageId: string) => ({ params: { path: { id: threadId, messageId } } });
  const onSettled = () => {
    void client.invalidateQueries({ queryKey: messageKeys.lines(threadId) });
    void client.invalidateQueries({ queryKey: messageKeys.threads });
  };
  return {
    edit: useMutation({
      mutationFn: ({ messageId, body }: { messageId: string; body: string }) =>
        checked(
          api.PATCH("/v1/messages/threads/{id}/messages/{messageId}", { ...path(messageId), body: { body } }),
        ),
      onSettled,
    }),
    remove: useMutation({
      mutationFn: ({ messageId, everyone }: { messageId: string; everyone: boolean }) =>
        done(
          api.DELETE("/v1/messages/threads/{id}/messages/{messageId}", {
            params: { path: { id: threadId, messageId }, query: { everyone } },
          }),
        ),
      onSettled,
    }),
    react: useMutation({
      mutationFn: ({ messageId, emoji }: { messageId: string; emoji: Reaction | null }) =>
        data(
          emoji === null
            ? api.DELETE("/v1/messages/threads/{id}/messages/{messageId}/reaction", path(messageId))
            : api.PUT("/v1/messages/threads/{id}/messages/{messageId}/reaction", {
                ...path(messageId),
                body: { emoji },
              }),
        ),
      onSettled,
    }),
  };
}

/** Pins, mutes, archives or marks unread: the person's own, never shown to the other side. */
export function useKeepThread(threadId: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (settings: ConversationSettings) =>
      data(
        api.PUT("/v1/messages/threads/{id}/settings", {
          params: { path: { id: threadId } },
          body: settings,
        }),
      ),
    onSuccess: (thread) => {
      client.setQueryData(messageKeys.thread(threadId), thread);
      void client.invalidateQueries({ queryKey: messageKeys.threads });
      void client.invalidateQueries({ queryKey: messageKeys.unread });
    },
  });
}

/** Looks for words in one conversation. In a POST body, so they're in no URL and no log. */
export function useSearchThread(threadId: string) {
  return useMutation({
    mutationFn: ({ q, before }: { q: string; before?: string | undefined }) =>
      data(
        api.POST("/v1/messages/threads/{id}/search", {
          params: { path: { id: threadId } },
          body: before ? { q, before } : { q },
        }),
      ),
  });
}

export function useMessagePreferences() {
  return useQuery({
    queryKey: messageKeys.preferences,
    queryFn: () => data(api.GET("/v1/messages/preferences")),
    staleTime: 60_000,
  });
}

export function useSaveMessagePreferences() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (preferences: MessagePreferences) =>
      data(api.PUT("/v1/messages/preferences", { body: preferences })),
    onSuccess: (saved) => {
      client.setQueryData(messageKeys.preferences, saved);
      void client.invalidateQueries({ queryKey: messageKeys.all });
    },
  });
}

/** Says an app has the other side's messages up to these. A lost one is said again with the next event. */
export const acknowledgeDelivered = (positions: { threadId: string; upTo: string }[]) =>
  done(api.POST("/v1/messages/delivered", { body: { positions } }));

export const sayTyping = (threadId: string, typing: boolean) =>
  done(
    api.POST("/v1/messages/threads/{id}/typing", { params: { path: { id: threadId } }, body: { typing } }),
  );

export const sayActive = () => done(api.POST("/v1/messages/active"));

let typingUntil: Readonly<Record<string, number>> = {};
const typingListeners = new Set<() => void>();
let typingTimer: ReturnType<typeof setTimeout> | undefined;

/** Drops whoever has said nothing for long enough, and wakes again when the next one is due. */
function expireTyping(next: Record<string, number>): void {
  clearTimeout(typingTimer);
  const now = Date.now();
  typingUntil = Object.fromEntries(Object.entries(next).filter(([, until]) => until > now));
  typingListeners.forEach((listener) => listener());
  const due = Object.values(typingUntil);
  if (due.length > 0) {
    typingTimer = setTimeout(() => expireTyping({ ...typingUntil }), Math.min(...due) - now + 20);
  }
}

/** Who is typing now, from the stream's `typing` event. */
export function setTyping(threads: { threadId: string; forMillis: number }[]): void {
  const now = Date.now();
  expireTyping(Object.fromEntries(threads.map((one) => [one.threadId, now + one.forMillis])));
}

/** Every conversation someone is typing in, by its id. */
export function useTypingThreads(): Readonly<Record<string, number>> {
  return useSyncExternalStore(
    (listener) => {
      typingListeners.add(listener);
      return () => typingListeners.delete(listener);
    },
    () => typingUntil,
    () => typingUntil,
  );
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
