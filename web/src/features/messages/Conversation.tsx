import { useQueryClient } from "@tanstack/react-query";
import { ChevronLeft, MessageSquare } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Link, useLocation } from "wouter";
import {
  linesOf,
  messageKeys,
  PartRefused,
  sayTyping,
  useKeepThread,
  useMarkThreadRead,
  useMessageActions,
  useMessagesStream,
  useSendMessage,
  useThread,
  useThreadLines,
  useTypingThreads,
  type ConversationSettings,
  type ThreadMessage,
} from "@/api/messages";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useNow } from "@/lib/clock";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";
import { nav } from "@site/site";
import type { MessageActions } from "./Bubble";
import { Composer, type Pending, type Refusal } from "./Composer";
import { ConversationHeader } from "./ConversationHeader";
import { DeleteMessage } from "./DeleteMessage";
import { MessageList } from "./MessageList";
import { ReportMessages } from "./ReportMessages";
import { composerState, otherName, sendFailure, starters, toMarkSeen } from "./rules";
import { SearchThread } from "./SearchThread";

const PANEL = "flex min-h-0 flex-1 flex-col overflow-hidden rounded-card border border-hairline bg-surface-1";

/** The conversation side while none is open: where to start, or that a session has none yet. */
export function NoConversation({
  missing,
  finding,
  none,
}: {
  missing: boolean;
  finding: boolean;
  /** The person has no conversations at all yet. */
  none: boolean;
}) {
  return (
    <div
      className={cn(
        PANEL,
        "items-center justify-center gap-2 px-6 text-center",
        !none && "xl:rounded-s-none",
      )}
    >
      {finding ? (
        <SkeletonLine size="body" width="w-48" />
      ) : (
        <>
          <MessageSquare aria-hidden="true" className="size-6 text-ink-subtle" strokeWidth={1.75} />
          <p className="text-body font-medium">
            {missing
              ? "No conversation for this session yet"
              : none
                ? "Your conversations show here"
                : "Choose a conversation"}
          </p>
          <p className="max-w-prose text-small text-ink-subtle">
            {missing
              ? "A conversation opens once a session has really run. If it ran, try again in a minute."
              : none
                ? nav.side === "renting"
                  ? "One opens after a session with a host. Message them from the session's page."
                  : "One opens after a renter's session on one of your laptops."
                : "Pick one on the left to read it and reply."}
          </p>
          {none && !missing && (
            <Link
              href={nav.side === "renting" ? "/sessions/" : "/laptops/"}
              className={cn(buttonClasses("primary"), "mt-2")}
            >
              {nav.side === "renting" ? "Your sessions" : "Your laptops"}
            </Link>
          )}
        </>
      )}
    </div>
  );
}

/**
 * One conversation (ADR 0078, ADR 0082): who it's with, the messages, and the composer. What's on screen is told to the
 * server as seen only while the tab is showing and the window has the focus. Plain text only: links are shown, never
 * followed.
 */
export function Conversation({ threadId, sessionId }: { threadId: string; sessionId: string | null }) {
  const client = useQueryClient();
  const [, navigate] = useLocation();
  const thread = useThread(threadId);
  const lines = useThreadLines(threadId);
  const stream = useMessagesStream();
  const send = useSendMessage(threadId);
  const markRead = useMarkThreadRead(threadId);
  const actions = useMessageActions(threadId);
  const keep = useKeepThread(threadId);
  const typing = useTypingThreads()[threadId] !== undefined;
  const now = useNow("half-minute");
  const [pending, setPending] = useState<Pending[]>([]);
  const [refusal, setRefusal] = useState<Refusal | null>(null);
  const [reporting, setReporting] = useState<{ messageId?: string } | null>(null);
  const [replyingTo, setReplyingTo] = useState<ThreadMessage | null>(null);
  const [editing, setEditing] = useState<ThreadMessage | null>(null);
  const [deleting, setDeleting] = useState<ThreadMessage | null>(null);
  const [searching, setSearching] = useState(false);
  const [target, setTarget] = useState<{ id: string } | null>(null);
  const [fill, setFill] = useState<{ text: string } | null>(null);
  const [inView, setInView] = useState<string | null>(null);
  const [attention, setAttention] = useState(0);
  const reported = useRef<string | null>(null);
  const leaving = useRef(false);
  const all = linesOf(lines.data);
  const stale = staleSince(thread, lines);

  // How far the person had read when this opened: where the "New messages" line goes, for as long as it stays open.
  const [opened, setOpened] = useState<{ unreadAfter: string | null | undefined } | null>(null);
  if (thread.data && opened === null) {
    setOpened({ unreadAfter: thread.data.unread > 0 ? (thread.data.readUpTo ?? null) : undefined });
  }

  useEffect(() => {
    const look = () => setAttention((count) => count + 1);
    const events = ["focus", "blur", "visibilitychange"] as const;
    events.forEach((event) => window.addEventListener(event, look));
    return () => events.forEach((event) => window.removeEventListener(event, look));
  }, []);

  // Seen: theirs on screen, in a tab that's showing, in a window with the focus.
  const readUpTo = thread.data?.readUpTo;
  const markedUnread = thread.data?.markedUnread ?? false;
  useEffect(() => {
    const upTo = toMarkSeen({
      newestInView: leaving.current || searching ? null : inView,
      readUpTo,
      reported: reported.current,
      markedUnread,
      visible: document.visibilityState === "visible",
      focused: document.hasFocus(),
    });
    if (upTo) {
      reported.current = upTo;
      markRead.mutate(upTo, {
        onError: () => {
          reported.current = null;
        },
      });
    }
    // markRead's identity changes every render; what's in view and what the server has are what matter.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [inView, attention, readUpTo, markedUnread, searching]);

  const deliver = async (outgoing: Pending) => {
    setPending((list) => [
      ...list.filter((one) => one.key !== outgoing.key),
      { ...outgoing, state: "sending" },
    ]);
    try {
      await send.mutateAsync(outgoing);
      await client.refetchQueries({ queryKey: messageKeys.lines(threadId) });
      setPending((list) => list.filter((one) => one.key !== outgoing.key));
      setRefusal(null);
      return true;
    } catch (error) {
      if (sendFailure(error) === "refused") {
        setPending((list) => list.filter((one) => one.key !== outgoing.key));
        refuse(error, outgoing.body);
        setReplyingTo(all.find((line) => line.id === outgoing.replyTo) ?? null);
        void client.invalidateQueries({ queryKey: messageKeys.thread(threadId) });
        return false;
      }
      setPending((list) => list.map((one) => (one.key === outgoing.key ? { ...one, state: "failed" } : one)));
      return true;
    }
  };

  const refuse = (error: unknown, text: string) =>
    setRefusal({
      message: problemMessage(error),
      text,
      part: error instanceof PartRefused ? error.part : undefined,
    });

  const change = (messageId: string, body: string) =>
    actions.edit.mutate(
      { messageId, body },
      {
        onSuccess: () => {
          setEditing(null);
          setRefusal(null);
        },
        onError: (error) => refuse(error, body),
      },
    );

  const keepAs = (settings: ConversationSettings) => {
    if (settings.unread) {
      // Still on screen, so reading it here mustn't take the mark straight off again.
      leaving.current = true;
      keep.mutate(settings, {
        onSuccess: () => navigate("/messages/"),
        onError: () => {
          leaving.current = false;
        },
      });
      return;
    }
    keep.mutate(settings);
  };

  if (thread.isPending) {
    return (
      <section aria-busy="true" aria-label="Conversation" className={cn(PANEL, "xl:rounded-s-none")}>
        <div className="flex flex-col gap-1 border-b border-hairline px-4 py-2">
          <SkeletonLine size="card" width="w-40" />
          <SkeletonLine size="caption" width="w-24" />
        </div>
        <LoadingLines />
      </section>
    );
  }
  if (thread.isError) {
    return (
      <section aria-label="Conversation" className={cn(PANEL, "justify-center px-6")}>
        <BackToList />
        <ErrorState
          error={thread.error}
          what="this conversation"
          onRetry={() => void thread.refetch()}
          retrying={thread.isRefetching}
        />
      </section>
    );
  }

  const conversation = thread.data;
  const other = otherName(conversation);
  const writable = composerState(conversation).kind === "open";
  const messageActions: MessageActions = {
    write: writable
      ? {
          reply: (line) => {
            setEditing(null);
            setReplyingTo(line);
          },
          react: (line, emoji) => actions.react.mutate({ messageId: line.id, emoji }),
          edit: (line) => {
            setReplyingTo(null);
            setEditing(line);
          },
        }
      : null,
    remove: (line) => {
      actions.remove.reset();
      setDeleting(line);
    },
    report: (line) => setReporting({ messageId: line.id }),
    jump: (id) => setTarget({ id }),
  };
  const failed = keep.error ?? actions.react.error;

  return (
    <section aria-label={`Conversation with ${other}`} className={cn(PANEL, "xl:rounded-s-none")}>
      <ConversationHeader
        thread={conversation}
        typing={typing}
        onSearch={() => setSearching(true)}
        onKeep={keepAs}
        onReport={() => setReporting({})}
      />
      {(stream.status === "down" || stale !== null) && (
        <div className="border-b border-hairline px-4 py-2">
          <StaleNotice updatedAt={stale ?? stream.since} stream={stream.status === "down"} />
        </div>
      )}
      {failed && (
        <div className="border-b border-hairline px-4 py-2">
          <Banner tone="danger">{problemMessage(failed)}</Banner>
        </div>
      )}
      {searching ? (
        <SearchThread
          threadId={threadId}
          other={other}
          onClose={() => setSearching(false)}
          onPick={(id) => {
            setSearching(false);
            setTarget({ id });
          }}
        />
      ) : lines.isPending ? (
        <LoadingLines />
      ) : lines.isError && !lines.data ? (
        <div className="flex flex-1 flex-col justify-center px-6">
          <ErrorState
            error={lines.error}
            what="the messages"
            onRetry={() => void lines.refetch()}
            retrying={lines.isRefetching}
          />
        </div>
      ) : (
        <MessageList
          lines={all}
          pending={pending}
          onRetry={(outgoing) => void deliver(outgoing)}
          actions={messageActions}
          other={other}
          unreadAfter={opened?.unreadAfter}
          older={{
            has: lines.hasNextPage,
            loading: lines.isFetchingNextPage,
            load: () => void lines.fetchNextPage(),
          }}
          target={target}
          onInView={setInView}
          empty={
            <div className="mt-auto flex flex-col items-start gap-2 py-4">
              <div className="flex flex-col gap-1">
                <p className="text-body font-medium">No messages yet</p>
                <p className="max-w-prose text-small text-ink-subtle">
                  Say hello, or ask about a session. Keep phone numbers, emails and payments on IdleO.
                </p>
              </div>
              {writable && (
                <div className="flex flex-wrap gap-2">
                  {starters(nav.side === "renting" ? "renter" : "host").map((text) => (
                    <Button
                      key={text}
                      variant="secondary"
                      data-testid="starter"
                      onClick={() => setFill({ text })}
                    >
                      {text}
                    </Button>
                  ))}
                </div>
              )}
            </div>
          }
        />
      )}
      <Composer
        thread={conversation}
        sessionId={sessionId}
        refusal={refusal}
        onDismissRefusal={() => setRefusal(null)}
        onSend={deliver}
        replyingTo={replyingTo}
        editing={editing}
        onCancel={() => {
          setReplyingTo(null);
          setEditing(null);
        }}
        onEdit={change}
        onTyping={(is) => void sayTyping(threadId, is).catch(() => undefined)}
        fill={fill}
      />
      {deleting && (
        <DeleteMessage
          line={deleting}
          now={now}
          busy={actions.remove.isPending}
          error={actions.remove.isError ? problemMessage(actions.remove.error) : null}
          onClose={() => setDeleting(null)}
          onRemove={(everyone) =>
            actions.remove.mutate(
              { messageId: deleting.id, everyone },
              { onSuccess: () => setDeleting(null) },
            )
          }
        />
      )}
      {reporting && (
        <ReportMessages
          threadId={threadId}
          messageId={reporting.messageId}
          other={other}
          open
          onOpenChange={(open) => !open && setReporting(null)}
        />
      )}
    </section>
  );
}

function LoadingLines() {
  return (
    <div className="flex flex-1 flex-col justify-end gap-4 p-4">
      <SkeletonLine size="body" width="w-64" />
      <div className="self-end">
        <SkeletonLine size="body" width="w-48" />
      </div>
      <SkeletonLine size="body" width="w-56" />
    </div>
  );
}

function BackToList() {
  return (
    <Link
      href="/messages/"
      className="mb-2 flex min-h-touch items-center gap-1 text-small text-ink-subtle hover:text-ink xl:hidden"
    >
      <ChevronLeft aria-hidden="true" className="size-4" strokeWidth={1.75} />
      Conversations
    </Link>
  );
}
