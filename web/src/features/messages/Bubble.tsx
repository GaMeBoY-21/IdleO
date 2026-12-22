import { Check, ClipboardCopy, CornerUpLeft, Flag, MoreHorizontal, Pencil, Trash2 } from "lucide-react";
import { DropdownMenu } from "radix-ui";
import { useRef, useState, type PointerEvent } from "react";
import { REACTIONS, type Reaction, type ThreadMessage } from "@/api/messages";
import { Button } from "@/components/ui/Button";
import { cn } from "@/lib/cn";
import { exactly, formatTime } from "@/lib/time";
import { bodyParts, canEdit, sessionTag } from "./rules";
import { Ticks } from "./Tick";

/** A touch held this long, without moving, opens a message's menu. */
const HOLD_MS = 450;

const menuItem =
  "flex min-h-control cursor-default items-center gap-2 rounded-control px-2 text-button outline-none select-none data-highlighted:bg-surface-3 pointer-coarse:min-h-touch";

export interface MessageActions {
  /** Null while the conversation takes no messages: then there's no replying, reacting or changing. */
  write: {
    reply: (line: ThreadMessage) => void;
    react: (line: ThreadMessage, emoji: Reaction | null) => void;
    edit: (line: ThreadMessage) => void;
  } | null;
  remove: (line: ThreadMessage) => void;
  report: (line: ThreadMessage) => void;
  jump: (messageId: string) => void;
}

/**
 * One message (ADR 0082): what it quotes, its words (code in monospace with Copy, links as plain text), when, "edited",
 * and on the person's own the tick; its reactions under it; and its menu, on hover and by keyboard on a laptop, by a
 * long press on a phone.
 */
export function Bubble({
  line,
  other,
  now,
  first,
  last,
  highlighted,
  actions,
}: {
  line: ThreadMessage;
  /** The other side, as the conversation names them. */
  other: string;
  now: number;
  /** The first and last of a run of one side's messages. */
  first: boolean;
  last: boolean;
  highlighted: boolean;
  actions: MessageActions;
}) {
  const [open, setOpen] = useState(false);
  const hold = useRef<{ timer: number; x: number; y: number } | null>(null);
  const touched = useRef(false);
  const deleted = line.deleted;
  const write = deleted ? null : actions.write;
  const reactions = line.reactions;

  const release = () => {
    if (hold.current) {
      window.clearTimeout(hold.current.timer);
      hold.current = null;
    }
  };
  const press = (event: PointerEvent) => {
    touched.current = event.pointerType === "touch";
    if (!touched.current) {
      return;
    }
    release();
    hold.current = {
      timer: window.setTimeout(() => setOpen(true), HOLD_MS),
      x: event.clientX,
      y: event.clientY,
    };
  };

  const quote = line.replyTo;
  return (
    <li
      data-testid="message"
      data-mine={line.mine ? "yes" : "no"}
      data-message={line.id}
      className={cn(
        "group flex flex-col gap-1 rounded-control",
        line.mine ? "items-end" : "items-start",
        first ? "mt-2" : "mt-1",
        highlighted && "bg-surface-3",
      )}
    >
      {/* Positioned, so the menu button hidden on a phone stays with its message: focus on it scrolls nothing else. */}
      <div className={cn("relative flex max-w-full items-center gap-1", line.mine && "flex-row-reverse")}>
        {/* The long press is one more way to the menu; its button is the way by keyboard and screen reader. */}
        <div
          role="presentation"
          onPointerDown={press}
          onPointerUp={release}
          onPointerCancel={release}
          onPointerMove={(event) => {
            const at = hold.current;
            if (at && Math.hypot(event.clientX - at.x, event.clientY - at.y) > 10) {
              release();
            }
          }}
          // A phone's own long-press menu would cover ours; a mouse's right click keeps the browser's.
          onContextMenu={(event) => {
            if (touched.current) {
              event.preventDefault();
              setOpen(true);
            }
          }}
          className={cn(
            "flex max-w-prose min-w-0 flex-col gap-1 rounded-card px-4 py-2 pointer-coarse:select-none",
            line.mine ? "bg-surface-3 text-ink" : "border border-hairline bg-canvas text-ink",
            line.mine && !last && "rounded-ee-tag",
            line.mine && !first && "rounded-se-tag",
            !line.mine && !last && "rounded-es-tag",
            !line.mine && !first && "rounded-ss-tag",
          )}
        >
          {quote && (
            <button
              type="button"
              data-testid="quote"
              onClick={() => actions.jump(quote.id)}
              className="flex min-h-6 flex-col rounded-tag border-s-2 border-hairline-strong bg-surface-2 px-2 py-1 text-start text-caption text-ink-subtle hover:text-ink"
            >
              <span className="font-medium" translate="no">
                {quote.mine ? <span translate="yes">You</span> : other}
              </span>
              {quote.body === null || quote.body === undefined ? (
                <em>Message deleted</em>
              ) : (
                <span translate="no" className="line-clamp-2 break-words">
                  {quote.body}
                </span>
              )}
            </button>
          )}
          {deleted ? (
            <p data-testid="deleted" className="text-body text-ink-subtle italic">
              Message deleted
            </p>
          ) : (
            <Words body={line.body} />
          )}
          {/* Watched: once this is on screen, the message has been read to its end. */}
          {!line.mine && <span aria-hidden="true" data-end={line.id} className="-mt-1 h-px w-full" />}
          <span className="flex items-center justify-end gap-2 self-end text-caption leading-none text-ink-subtle">
            {line.sessionId && <span>About session {sessionTag(line.sessionId)}</span>}
            {line.editedAt && !deleted && (
              <span data-testid="edited" title={exactly(line.editedAt)}>
                edited
              </span>
            )}
            <time dateTime={line.createdAt} title={exactly(line.createdAt)} className="tabular">
              {formatTime(line.createdAt)}
            </time>
            {line.state && !deleted && <Ticks state={line.state} seenAt={line.seenAt} />}
          </span>
        </div>
        <DropdownMenu.Root open={open} onOpenChange={setOpen} modal={false}>
          <DropdownMenu.Trigger asChild>
            <button
              type="button"
              aria-label={`Actions for the message of ${formatTime(line.createdAt)}`}
              data-testid="message-actions"
              className="flex size-8 shrink-0 items-center justify-center rounded-control text-ink-subtle opacity-0 group-hover:opacity-100 hover:bg-surface-2 hover:text-ink focus-visible:opacity-100 data-[state=open]:opacity-100 pointer-coarse:sr-only"
            >
              <MoreHorizontal aria-hidden="true" className="size-4" strokeWidth={1.75} />
            </button>
          </DropdownMenu.Trigger>
          <DropdownMenu.Portal>
            <DropdownMenu.Content
              align={line.mine ? "end" : "start"}
              sideOffset={4}
              collisionPadding={8}
              // A finger lifting after a long press mustn't pick what appeared under it.
              className="appear z-popover w-menu rounded-card border border-hairline-strong bg-surface-2 p-1 shadow-menu"
            >
              {write && (
                <>
                  <DropdownMenu.Group aria-label="React" className="flex justify-between">
                    {REACTIONS.map((emoji) => {
                      const mine = reactions.some((one) => one.mine && one.emoji === emoji);
                      return (
                        <DropdownMenu.Item
                          key={emoji}
                          data-testid="react-option"
                          aria-label={mine ? `Take off your ${emoji}` : `React ${emoji}`}
                          translate="no"
                          onSelect={() => write.react(line, mine ? null : emoji)}
                          className={cn(
                            "flex size-8 cursor-default items-center justify-center rounded-control text-card outline-none select-none data-highlighted:bg-surface-3 pointer-coarse:size-10",
                            mine && "border border-hairline-strong bg-surface-3",
                          )}
                        >
                          {emoji}
                        </DropdownMenu.Item>
                      );
                    })}
                  </DropdownMenu.Group>
                  <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
                  <DropdownMenu.Item
                    data-testid="action-reply"
                    className={menuItem}
                    onSelect={() => write.reply(line)}
                  >
                    <CornerUpLeft aria-hidden="true" className="size-4" strokeWidth={1.75} />
                    Reply
                  </DropdownMenu.Item>
                </>
              )}
              {!deleted && (
                <DropdownMenu.Item
                  className={menuItem}
                  onSelect={() => void navigator.clipboard.writeText(line.body).catch(() => undefined)}
                >
                  <ClipboardCopy aria-hidden="true" className="size-4" strokeWidth={1.75} />
                  Copy
                </DropdownMenu.Item>
              )}
              {write && canEdit(line, now) && (
                <DropdownMenu.Item
                  data-testid="action-edit"
                  className={menuItem}
                  onSelect={() => write.edit(line)}
                >
                  <Pencil aria-hidden="true" className="size-4" strokeWidth={1.75} />
                  Edit
                </DropdownMenu.Item>
              )}
              <DropdownMenu.Item
                data-testid="action-delete"
                className={menuItem}
                onSelect={() => actions.remove(line)}
              >
                <Trash2 aria-hidden="true" className="size-4" strokeWidth={1.75} />
                Delete
              </DropdownMenu.Item>
              {!line.mine && (
                <DropdownMenu.Item
                  className={cn(menuItem, "text-danger")}
                  onSelect={() => actions.report(line)}
                >
                  <Flag aria-hidden="true" className="size-4" strokeWidth={1.75} />
                  Report
                </DropdownMenu.Item>
              )}
            </DropdownMenu.Content>
          </DropdownMenu.Portal>
        </DropdownMenu.Root>
      </div>
      {reactions.length > 0 && !deleted && (
        <ul aria-label="Reactions" className="flex gap-1">
          {reactions.map((reaction) => (
            <li key={String(reaction.mine)}>
              {reaction.mine && write ? (
                <button
                  type="button"
                  data-testid="reaction"
                  aria-label={`Take off your ${reaction.emoji}`}
                  translate="no"
                  onClick={() => write.react(line, null)}
                  className="flex min-h-6 items-center rounded-full border border-hairline-strong bg-surface-3 px-2 text-small pointer-coarse:min-h-touch"
                >
                  {reaction.emoji}
                </button>
              ) : (
                <span
                  data-testid="reaction"
                  translate="no"
                  className="flex min-h-6 items-center rounded-full border border-hairline bg-surface-2 px-2 text-small"
                >
                  {reaction.emoji}
                </span>
              )}
            </li>
          ))}
        </ul>
      )}
    </li>
  );
}

/** A message's words: plain text, never followed or rendered; `code` and ``` blocks in monospace. */
export function Words({ body }: { body: string }) {
  return (
    <div translate="no" className="text-body break-words whitespace-pre-wrap">
      {bodyParts(body).map((part, at) =>
        part.kind === "block" ? (
          <div key={at} className="my-1 rounded-control border border-hairline bg-surface-2">
            <pre className="px-4 py-2 font-mono text-small break-words whitespace-pre-wrap">
              <code>{part.text}</code>
            </pre>
            <div className="flex justify-end border-t border-hairline">
              <CopyCode text={part.text} />
            </div>
          </div>
        ) : part.kind === "code" ? (
          <code key={at} className="rounded-tag bg-surface-2 px-1 font-mono text-small">
            {part.text}
          </code>
        ) : (
          <span key={at}>{part.text}</span>
        ),
      )}
    </div>
  );
}

/** Its own small button, not ui/CopyButton, which would have to travel with the host site's first screen. */
function CopyCode({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  const Icon = copied ? Check : ClipboardCopy;
  return (
    <Button
      variant="ghost"
      data-state={copied ? "copied" : undefined}
      onClick={() => void navigator.clipboard.writeText(text).then(() => setCopied(true))}
    >
      <Icon aria-hidden="true" className="size-4" strokeWidth={1.75} />
      {copied ? "Copied" : "Copy the code"}
    </Button>
  );
}
