import { useQueryClient } from "@tanstack/react-query";
import { ChevronLeft, MessageSquare, MoreHorizontal } from "lucide-react";
import { DropdownMenu } from "radix-ui";
import { useEffect, useRef, useState } from "react";
import { Link } from "wouter";
import {
  linesOf,
  messageKeys,
  useBlock,
  useMarkThreadRead,
  useMessagesStream,
  useSendMessage,
  useThread,
  useThreadLines,
  type MessageThread,
  type ThreadMessage,
} from "@/api/messages";
import { Button, buttonClasses } from "@/components/ui/Button";
import { ConfirmDialog } from "@/components/ui/Sheet";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { Moment } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";
import { nav } from "@site/site";
import { Composer, type Pending } from "./Composer";
import { ReportMessages } from "./ReportMessages";
import { gpuName, lineNote, otherName, sendFailure, sessionTag } from "./rules";

const PANEL = "flex min-h-0 flex-1 flex-col overflow-hidden rounded-card border border-hairline bg-surface-1";

const menuItem =
  "flex min-h-control cursor-default items-center gap-2 rounded-control px-2 text-button outline-none select-none data-highlighted:bg-surface-3 pointer-coarse:min-h-touch";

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
    <div className={cn(PANEL, "items-center justify-center gap-2 px-6 text-center")}>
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
 * One conversation (ADR 0078): the other side's @username and the GPU, the sessions between them as chips, the
 * messages oldest first with older ones a button away, and the composer. Plain text only: links are shown, never
 * followed. Opening it marks it read up to its newest message.
 */
export function Conversation({ threadId, sessionId }: { threadId: string; sessionId: string | null }) {
  const client = useQueryClient();
  const thread = useThread(threadId);
  const lines = useThreadLines(threadId);
  const stream = useMessagesStream();
  const send = useSendMessage(threadId);
  const markRead = useMarkThreadRead(threadId);
  const [pending, setPending] = useState<Pending[]>([]);
  const [refusal, setRefusal] = useState<{ error: unknown; text: string } | null>(null);
  const [reporting, setReporting] = useState<{ messageId?: string } | null>(null);
  const end = useRef<HTMLDivElement>(null);
  const scroller = useRef<HTMLDivElement>(null);
  const all = linesOf(lines.data);
  const newest = all.at(-1);
  const stale = staleSince(thread, lines);

  // Read up to the newest of theirs once it's on screen.
  const unread = thread.data?.unread ?? 0;
  useEffect(() => {
    if (newest && unread > 0 && !markRead.isPending && document.visibilityState === "visible") {
      markRead.mutate(newest.id);
    }
    // markRead's identity changes every render; the newest message and the count are what matter.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [newest?.id, unread]);

  // The newest message in view: on opening, and when one arrives or is sent. On a laptop the pane scrolls by itself,
  // never the window; on a phone the window is what scrolls.
  useEffect(() => {
    const box = scroller.current;
    if (box && box.scrollHeight > box.clientHeight) {
      box.scrollTop = box.scrollHeight;
    } else {
      end.current?.scrollIntoView({ block: "end" });
    }
  }, [newest?.id, pending.length]);

  const deliver = async (outgoing: Pending) => {
    setPending((now) => [
      ...now.filter((one) => one.key !== outgoing.key),
      { ...outgoing, state: "sending" },
    ]);
    try {
      await send.mutateAsync(outgoing);
      await client.refetchQueries({ queryKey: messageKeys.lines(threadId) });
      setPending((now) => now.filter((one) => one.key !== outgoing.key));
      setRefusal(null);
      return true;
    } catch (error) {
      if (sendFailure(error) === "refused") {
        setPending((now) => now.filter((one) => one.key !== outgoing.key));
        setRefusal({ error, text: outgoing.body });
        void client.invalidateQueries({ queryKey: messageKeys.thread(threadId) });
        return false;
      }
      setPending((now) => now.map((one) => (one.key === outgoing.key ? { ...one, state: "failed" } : one)));
      return true;
    }
  };

  if (thread.isPending) {
    return (
      <section aria-busy="true" aria-label="Conversation" className={PANEL}>
        <div className="flex flex-col gap-1 border-b border-hairline px-4 py-4">
          <SkeletonLine size="card" width="w-40" />
          <SkeletonLine size="caption" width="w-24" />
        </div>
        <div className="flex flex-1 flex-col justify-end gap-4 p-4">
          <SkeletonLine size="body" width="w-64" />
          <div className="self-end">
            <SkeletonLine size="body" width="w-48" />
          </div>
          <SkeletonLine size="body" width="w-56" />
        </div>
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
  return (
    <section aria-label={`Conversation with ${otherName(conversation)}`} className={PANEL}>
      <Header thread={conversation} onReport={() => setReporting({})} />
      {(stream.status === "down" || stale !== null) && (
        <div className="border-b border-hairline px-4 py-2">
          <StaleNotice updatedAt={stale ?? stream.since} stream={stream.status === "down"} />
        </div>
      )}
      <div
        ref={scroller}
        className="flex min-h-0 flex-1 flex-col overflow-y-auto px-4 py-4"
        aria-live="polite"
      >
        {lines.hasNextPage && (
          <div className="flex justify-center pb-4">
            <Button
              variant="ghost"
              busy={lines.isFetchingNextPage}
              onClick={() => void lines.fetchNextPage()}
            >
              Show older messages
            </Button>
          </div>
        )}
        {lines.isPending ? (
          <div className="flex flex-1 flex-col justify-end gap-4">
            <SkeletonLine size="body" width="w-64" />
            <SkeletonLine size="body" width="w-48" />
          </div>
        ) : lines.isError ? (
          <ErrorState
            error={lines.error}
            what="the messages"
            onRetry={() => void lines.refetch()}
            retrying={lines.isRefetching}
          />
        ) : all.length === 0 && pending.length === 0 ? (
          <div className="flex flex-1 flex-col justify-end">
            <EmptyState title="No messages yet">
              Say hello, or ask about a session. Keep phone numbers, emails and payments on IdleO.
            </EmptyState>
          </div>
        ) : (
          <ol className="mt-auto flex flex-col gap-2">
            {all.map((line) => (
              <Line
                key={line.id}
                line={line}
                onReport={
                  line.mine || line.kind !== "text" ? undefined : () => setReporting({ messageId: line.id })
                }
              />
            ))}
            {pending.map((outgoing) => (
              <PendingLine key={outgoing.key} outgoing={outgoing} onRetry={() => void deliver(outgoing)} />
            ))}
          </ol>
        )}
        <div ref={end} />
      </div>
      <Composer
        thread={conversation}
        sessionId={sessionId}
        refusal={refusal === null ? null : { message: problemMessage(refusal.error), text: refusal.text }}
        onDismissRefusal={() => setRefusal(null)}
        onSend={deliver}
      />
      {reporting && (
        <ReportMessages
          threadId={threadId}
          messageId={reporting.messageId}
          other={otherName(conversation)}
          open
          onOpenChange={(open) => !open && setReporting(null)}
        />
      )}
    </section>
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

function Header({ thread, onReport }: { thread: MessageThread; onReport: () => void }) {
  const block = useBlock(thread.id);
  const [confirming, setConfirming] = useState(false);
  const gpu = gpuName(thread.gpu);
  const name = otherName(thread);
  return (
    <header className="flex flex-col gap-2 border-b border-hairline px-4 py-4">
      <div className="flex items-center gap-2">
        <Link
          href="/messages/"
          aria-label="Back to conversations"
          className="flex size-touch shrink-0 items-center justify-center rounded-control border border-hairline xl:hidden"
        >
          <ChevronLeft aria-hidden="true" className="size-5" strokeWidth={2} />
        </Link>
        <div className="flex min-w-0 flex-1 flex-col">
          <h2 className="truncate text-card">{name}</h2>
          {gpu && <p className="truncate text-caption text-ink-subtle">{gpu}</p>}
        </div>
        <DropdownMenu.Root modal={false}>
          <DropdownMenu.Trigger asChild>
            <button
              type="button"
              aria-label="More for this conversation"
              className="flex size-8 items-center justify-center rounded-control border border-hairline text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch"
            >
              <MoreHorizontal aria-hidden="true" className="size-4" strokeWidth={1.75} />
            </button>
          </DropdownMenu.Trigger>
          <DropdownMenu.Portal>
            <DropdownMenu.Content
              align="end"
              sideOffset={8}
              className="appear z-popover w-menu rounded-card border border-hairline-strong bg-surface-2 p-1 shadow-menu"
            >
              {thread.blockedByMe ? (
                <DropdownMenu.Item className={menuItem} onSelect={() => block.mutate(false)}>
                  Unblock {name}
                </DropdownMenu.Item>
              ) : (
                <DropdownMenu.Item className={menuItem} onSelect={() => setConfirming(true)}>
                  Block {name}
                </DropdownMenu.Item>
              )}
              <DropdownMenu.Item className={cn(menuItem, "text-danger")} onSelect={onReport}>
                Report this conversation
              </DropdownMenu.Item>
            </DropdownMenu.Content>
          </DropdownMenu.Portal>
        </DropdownMenu.Root>
      </div>
      {thread.sessions.length > 0 && (
        <ul aria-label="Sessions between you" className="flex flex-wrap gap-2">
          {thread.sessions.slice(0, 6).map((session) => (
            <li key={session.sessionId}>
              <SessionChip sessionId={session.sessionId} gpu={session.gpu ?? null} />
            </li>
          ))}
        </ul>
      )}
      <ConfirmDialog
        open={confirming}
        onOpenChange={setConfirming}
        title={`Block ${name}?`}
        description="Neither of you can send messages here until you unblock them. You both can still read what's here."
        confirm={`Block ${name}`}
        keep="Keep talking"
        busy={block.isPending}
        error={block.isError ? problemMessage(block.error) : undefined}
        onConfirm={() => block.mutate(true, { onSuccess: () => setConfirming(false) })}
      />
    </header>
  );
}

/** A session between them: on the renter app a link to its page; the host site has no session page, so a tag. */
export function SessionChip({ sessionId, gpu }: { sessionId: string; gpu: string | null }) {
  const label = `Session ${sessionTag(sessionId)}${gpu ? ` · ${gpuName(gpu)}` : ""}`;
  const shape =
    "inline-flex min-h-6 items-center rounded-tag border border-hairline px-2 text-caption text-ink-subtle";
  return nav.side === "renting" ? (
    <Link href={`/session/?id=${sessionId}`} className={cn(shape, "hover:bg-surface-2 hover:text-ink")}>
      {label}
    </Link>
  ) : (
    <span className={cn(shape, "bg-surface-2")}>{label}</span>
  );
}

function Line({ line, onReport }: { line: ThreadMessage; onReport: (() => void) | undefined }) {
  const note = lineNote(line);
  if (note) {
    return (
      <li className="py-1 text-center text-caption text-ink-subtle">
        {note} · <Moment value={line.createdAt} />
      </li>
    );
  }
  return (
    <li
      data-testid="message"
      data-mine={line.mine ? "yes" : "no"}
      className={cn("group flex flex-col gap-1", line.mine ? "items-end" : "items-start")}
    >
      <p
        translate="no"
        className={cn(
          "max-w-prose rounded-card px-4 py-2 text-body break-words whitespace-pre-wrap",
          line.mine ? "bg-surface-3 text-ink" : "border border-hairline bg-canvas text-ink",
        )}
      >
        {line.body}
      </p>
      <span className="flex items-center gap-2 text-caption text-ink-subtle">
        {line.sessionId && <span>About session {sessionTag(line.sessionId)}</span>}
        <Moment value={line.createdAt} />
        {onReport && (
          <button
            type="button"
            onClick={onReport}
            className="min-h-6 rounded-control px-1 text-caption text-ink-subtle underline-offset-2 hover:text-ink hover:underline pointer-coarse:min-h-touch"
          >
            Report
          </button>
        )}
      </span>
    </li>
  );
}

function PendingLine({ outgoing, onRetry }: { outgoing: Pending; onRetry: () => void }) {
  return (
    <li data-testid="pending" data-state={outgoing.state} className="flex flex-col items-end gap-1">
      <p
        translate="no"
        className={cn(
          "max-w-prose rounded-card px-4 py-2 text-body break-words whitespace-pre-wrap",
          outgoing.state === "failed"
            ? "border border-danger bg-canvas text-ink"
            : "bg-surface-3 text-ink-subtle",
        )}
      >
        {outgoing.body}
      </p>
      {outgoing.state === "failed" ? (
        <span className="flex items-center gap-2 text-caption text-danger">
          Not sent.
          <Button variant="ghost" onClick={onRetry}>
            Retry
          </Button>
        </span>
      ) : (
        <span className="text-caption text-ink-subtle">Sending…</span>
      )}
    </li>
  );
}
