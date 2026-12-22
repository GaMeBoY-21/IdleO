import { BellOff, ChevronLeft, MoreHorizontal, Search } from "lucide-react";
import { DropdownMenu } from "radix-ui";
import { useState } from "react";
import { Link } from "wouter";
import { useBlock, type ConversationSettings, type MessageThread } from "@/api/messages";
import { ConfirmDialog } from "@/components/ui/Sheet";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";
import { exactly } from "@/lib/time";
import { nav } from "@site/site";
import { gpuName, otherName, sessionTag } from "./rules";

const menuItem =
  "flex min-h-control cursor-default items-center gap-2 rounded-control px-2 text-button outline-none select-none data-highlighted:bg-surface-3 pointer-coarse:min-h-touch";

const headerButton =
  "flex size-8 shrink-0 items-center justify-center rounded-control border border-hairline text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch";

/**
 * Who the conversation is with (ADR 0082): their @username, whether they're typing or here, the GPU, the search, and
 * what the person can do with the conversation: pin it, mute it, archive it, mark it unread, block or report.
 */
export function ConversationHeader({
  thread,
  typing,
  onSearch,
  onKeep,
  onReport,
}: {
  thread: MessageThread;
  typing: boolean;
  onSearch: () => void;
  onKeep: (settings: ConversationSettings) => void;
  onReport: () => void;
}) {
  const block = useBlock(thread.id);
  const [confirming, setConfirming] = useState(false);
  const gpu = gpuName(thread.gpu);
  const name = otherName(thread);
  const here = typing
    ? "typing…"
    : thread.presence === "online"
      ? "Online"
      : thread.presence === "today"
        ? "Active today"
        : null;
  return (
    <header className="flex flex-col gap-2 border-b border-hairline px-4 py-2">
      <div className="flex items-center gap-2">
        <Link href="/messages/" aria-label="Back to conversations" className={cn(headerButton, "xl:hidden")}>
          <ChevronLeft aria-hidden="true" className="size-5" strokeWidth={2} />
        </Link>
        <div className="flex min-w-0 flex-1 flex-col">
          <h2 className="flex min-w-0 items-center gap-2 text-card">
            <span className="truncate">{name}</span>
            {thread.mutedUntil && (
              <span role="img" aria-label="Muted" title={exactly(thread.mutedUntil)}>
                <BellOff aria-hidden="true" className="size-3.5 text-ink-subtle" strokeWidth={1.75} />
              </span>
            )}
          </h2>
          <p className="flex min-w-0 gap-1 truncate text-caption text-ink-subtle">
            {here && (
              <span
                data-testid="presence"
                data-state={typing ? "typing" : thread.presence}
                className="shrink-0"
              >
                {here}
              </span>
            )}
            {here && gpu && <span aria-hidden="true">·</span>}
            {gpu && <span className="truncate">{gpu}</span>}
          </p>
        </div>
        <button
          type="button"
          aria-label="Search this conversation"
          onClick={onSearch}
          className={headerButton}
        >
          <Search aria-hidden="true" className="size-4" strokeWidth={1.75} />
        </button>
        <DropdownMenu.Root modal={false}>
          <DropdownMenu.Trigger asChild>
            <button type="button" aria-label="More for this conversation" className={headerButton}>
              <MoreHorizontal aria-hidden="true" className="size-4" strokeWidth={1.75} />
            </button>
          </DropdownMenu.Trigger>
          <DropdownMenu.Portal>
            <DropdownMenu.Content
              align="end"
              sideOffset={8}
              collisionPadding={8}
              className="appear z-popover max-h-(--radix-dropdown-menu-content-available-height) w-menu overflow-y-auto rounded-card border border-hairline-strong bg-surface-2 p-1 shadow-menu"
            >
              <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ pinned: !thread.pinned })}>
                {thread.pinned ? "Unpin" : "Pin to the top"}
              </DropdownMenu.Item>
              <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ archived: !thread.archived })}>
                {thread.archived ? "Take out of the archive" : "Archive"}
              </DropdownMenu.Item>
              <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ unread: true })}>
                Mark as unread
              </DropdownMenu.Item>
              <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
              {thread.mutedUntil ? (
                <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ mute: "off" })}>
                  Unmute
                </DropdownMenu.Item>
              ) : (
                <>
                  <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ mute: "8h" })}>
                    Mute for 8 hours
                  </DropdownMenu.Item>
                  <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ mute: "week" })}>
                    Mute for a week
                  </DropdownMenu.Item>
                  <DropdownMenu.Item className={menuItem} onSelect={() => onKeep({ mute: "always" })}>
                    Mute until I unmute
                  </DropdownMenu.Item>
                </>
              )}
              <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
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
        <ul aria-label="Sessions between you" className="flex gap-2 overflow-x-auto md:flex-wrap">
          {thread.sessions.slice(0, 6).map((session) => (
            <li key={session.sessionId} className="shrink-0">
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
function SessionChip({ sessionId, gpu }: { sessionId: string; gpu: string | null }) {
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
