import { say } from "virtual:words";
import { Smile, X } from "lucide-react";
import { Popover } from "radix-ui";
import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import type { MessageThread, Outgoing, ThreadMessage } from "@/api/messages";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Moment } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { readDraft, writeDraft } from "./drafts";
import { composerState, countShown, EMOJI, keyIntent, otherName, sendable, sessionTag } from "./rules";

/** A message on its way: shown in the conversation until the server has it, or marked, with Retry, if it never got it. */
export interface Pending extends Outgoing {
  state: "sending" | "failed";
}

/** Why the server said no, with the words to give back and, for contact details, the part of them to change. */
export interface Refusal {
  message: string;
  text: string;
  part?: string | undefined;
}

/** How often "typing…" is said while the person types. */
const TYPING_EVERY_MS = 3000;
/** Says the person is typing at most every 3 seconds, and at once that they've emptied the box. */
function signalTyping(said: { current: number }, text: string, send: (typing: boolean) => void): void {
  if (text.trim() === "") {
    if (said.current !== 0) {
      said.current = 0;
      send(false);
    }
  } else if (Date.now() - said.current >= TYPING_EVERY_MS) {
    said.current = Date.now();
    send(true);
  }
}

/** The box grows with its words to about this height, six lines, and then scrolls. */
const TALLEST_PX = 164;

const iconButton =
  "flex size-control shrink-0 items-center justify-center rounded-control border border-hairline text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch";

/**
 * The composer (ADR 0078, ADR 0082): Enter sends, Shift+Enter starts a new line, the box grows with its words, and the
 * count shows near the 2,000-character limit. What's typed is kept in this browser until it's sent. A session the
 * person came from ("Message the host" on its page) rides on the next message, as a chip they can take off; so does the
 * message being replied to. Changing a message uses the same box. When the server refuses (contact details, a block, a
 * limit, the switch), the words come back with the reason, the part to change selected. While the conversation can't
 * take messages, it says why instead.
 */
export function Composer({
  thread,
  sessionId,
  refusal,
  onDismissRefusal,
  onSend,
  replyingTo = null,
  editing = null,
  onCancel,
  onEdit,
  onTyping,
  fill = null,
}: {
  thread: MessageThread;
  sessionId: string | null;
  refusal: Refusal | null;
  onDismissRefusal: () => void;
  /** Sends; true once it's out of the composer's hands (sent, or kept to retry). */
  onSend: (outgoing: Pending) => Promise<boolean>;
  /** The message the next one answers. */
  replyingTo?: ThreadMessage | null;
  /** The person's own message being changed. */
  editing?: ThreadMessage | null;
  /** Leaves off replying or changing. */
  onCancel?: () => void;
  onEdit?: (messageId: string, body: string) => void;
  /** Says the person is typing, or has emptied the box. */
  onTyping?: (typing: boolean) => void;
  /** Words to put in the box, from a starter; a new object fills it again. */
  fill?: { text: string } | null;
}) {
  const id = useId();
  const [draft, setDraft] = useState(() => readDraft(thread.id));
  const [change, setChange] = useState("");
  const [about, setAbout] = useState<string | null>(
    sessionId !== null && thread.sessions.some((session) => session.sessionId === sessionId)
      ? sessionId
      : null,
  );
  const box = useRef<HTMLTextAreaElement>(null);
  const saidTyping = useRef(0);
  const state = composerState(thread);
  const text = editing ? change : draft;

  const write = (next: string) => {
    if (editing) {
      setChange(next);
      return;
    }
    setDraft(next);
    writeDraft(thread.id, next);
  };

  // A message chosen to change puts its words in the box as it's chosen.
  const [changing, setChanging] = useState<string | null>(null);
  if ((editing?.id ?? null) !== changing) {
    setChanging(editing?.id ?? null);
    setChange(editing?.body ?? "");
  }
  // A refused message comes back to be changed: its words into the box as the refusal arrives, then the focus.
  const [restored, setRestored] = useState<Refusal | null>(null);
  if (refusal !== restored) {
    setRestored(refusal);
    if (refusal && !editing) {
      setDraft(refusal.text);
    }
  }
  const [filled, setFilled] = useState<{ text: string } | null>(null);
  if (fill !== filled) {
    setFilled(fill);
    if (fill) {
      setDraft(fill.text);
    }
  }
  useEffect(() => {
    const at = box.current;
    if (refusal && at) {
      if (!editing) {
        writeDraft(thread.id, refusal.text);
      }
      at.focus();
      const start = refusal.part ? at.value.indexOf(refusal.part) : -1;
      if (refusal.part && start >= 0) {
        at.setSelectionRange(start, start + refusal.part.length);
      }
    }
    // Once for each refusal: what was being done when it came is what it was about.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refusal]);
  useEffect(() => {
    if (fill || editing || replyingTo) {
      box.current?.focus();
    }
    // Focus follows the choice, not every change to the message behind it.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [fill, editing?.id, replyingTo?.id]);

  useLayoutEffect(() => {
    const at = box.current;
    if (at) {
      at.style.height = "auto";
      at.style.height = `${Math.min(at.scrollHeight + 2, TALLEST_PX)}px`;
    }
  }, [text, state.kind]);

  if (state.kind !== "open") {
    return (
      <div className="border-t border-hairline px-4 py-4">
        <p role="status" className="text-small text-ink-subtle">
          {state.kind === "paused" && "Messages are paused for now. You can still read them."}
          {state.kind === "blocked-by-me" &&
            `You blocked ${otherName(thread)}. Unblock them from ⋯ to send a message.`}
          {state.kind === "blocked-by-them" && "You can't send messages in this conversation any more."}
          {state.kind === "closed" && "Their account was deleted, so this conversation is closed."}
          {state.kind === "restricted" && (
            <>
              Your messages are restricted until <Moment value={state.until} />. You can still read them.
            </>
          )}
        </p>
      </div>
    );
  }

  const count = countShown(text);
  const ready = sendable(text);

  const typed = (next: string) => {
    write(next);
    if (!editing && onTyping) {
      signalTyping(saidTyping, next, onTyping);
    }
  };

  const submit = () => {
    if (!ready) {
      return;
    }
    if (editing) {
      onDismissRefusal();
      onEdit?.(editing.id, text.trim());
      return;
    }
    const outgoing: Pending = {
      body: text.trim(),
      sessionId: about ?? undefined,
      replyTo: replyingTo?.id,
      key: crypto.randomUUID(),
      state: "sending",
    };
    write("");
    saidTyping.current = 0;
    setAbout(null);
    onDismissRefusal();
    onCancel?.();
    void onSend(outgoing);
  };

  const insert = (emoji: string) => {
    const at = box.current;
    const start = at?.selectionStart ?? text.length;
    const end = at?.selectionEnd ?? text.length;
    typed(`${text.slice(0, start)}${emoji}${text.slice(end)}`);
    requestAnimationFrame(() => at?.setSelectionRange(start + emoji.length, start + emoji.length));
  };

  const quoted = editing ?? replyingTo;
  return (
    <form
      className="flex flex-col gap-2 border-t border-hairline px-4 pt-2 pb-2"
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      {refusal && (
        <Banner tone="warning">
          {refusal.message}
          {refusal.part && (
            <>
              {" "}
              <span>Change this part:</span> <strong translate="no">{refusal.part}</strong>
            </>
          )}
        </Banner>
      )}
      {quoted && (
        <div className="flex items-center gap-2 border-s-2 border-hairline-strong ps-2">
          <p className="min-w-0 flex-1 truncate text-caption text-ink-subtle">
            <span className="font-medium text-ink">
              {editing ? "Changing your message" : quoted.mine ? "Replying to yourself" : "Replying"}
            </span>{" "}
            <span translate="no">{quoted.body}</span>
          </p>
          <button
            type="button"
            aria-label={editing ? "Stop changing the message" : "Don't reply to this message"}
            onClick={onCancel}
            className="flex size-6 shrink-0 items-center justify-center rounded-control text-ink-subtle hover:bg-surface-3 hover:text-ink pointer-coarse:size-touch"
          >
            <X aria-hidden="true" className="size-3.5" strokeWidth={2} />
          </button>
        </div>
      )}
      {about && !editing && (
        <span className="inline-flex min-h-6 items-center gap-1 self-start rounded-tag border border-hairline bg-surface-2 ps-2 text-caption text-ink-subtle">
          About session {sessionTag(about)}
          <button
            type="button"
            aria-label="Don't attach the session"
            onClick={() => setAbout(null)}
            className="flex size-6 items-center justify-center rounded-control hover:bg-surface-3 hover:text-ink pointer-coarse:size-touch"
          >
            <X aria-hidden="true" className="size-3" strokeWidth={2} />
          </button>
        </span>
      )}
      <div className="flex items-end gap-2">
        <Popover.Root>
          <Popover.Trigger asChild>
            <button type="button" aria-label="Add an emoji" className={iconButton}>
              <Smile aria-hidden="true" className="size-4" strokeWidth={1.75} />
            </button>
          </Popover.Trigger>
          <Popover.Portal>
            <Popover.Content
              align="start"
              side="top"
              sideOffset={8}
              collisionPadding={8}
              aria-label="Emoji"
              className="appear z-popover grid grid-cols-8 gap-1 rounded-card border border-hairline-strong bg-surface-2 p-2 shadow-menu"
            >
              {EMOJI.map((emoji) => (
                <Popover.Close key={emoji} asChild>
                  <button
                    type="button"
                    translate="no"
                    onClick={() => insert(emoji)}
                    className="flex size-8 items-center justify-center rounded-control text-card hover:bg-surface-3 pointer-coarse:size-10"
                  >
                    {emoji}
                  </button>
                </Popover.Close>
              ))}
            </Popover.Content>
          </Popover.Portal>
        </Popover.Root>
        <label htmlFor={id} className="sr-only">
          Message {otherName(thread)}
        </label>
        <textarea
          ref={box}
          id={id}
          rows={1}
          value={text}
          placeholder={say(`Message ${otherName(thread)}`)}
          data-testid="composer"
          aria-describedby={`${id}-help`}
          onChange={(event) => typed(event.target.value)}
          onKeyDown={(event) => {
            if (event.key === "Escape" && quoted) {
              event.preventDefault();
              onCancel?.();
              return;
            }
            if (
              keyIntent({
                key: event.key,
                shiftKey: event.shiftKey,
                isComposing: event.nativeEvent.isComposing,
              }) === "send"
            ) {
              event.preventDefault();
              submit();
            }
          }}
          className="min-h-control min-w-0 flex-1 resize-none rounded-control border border-control bg-canvas px-4 py-2 text-body text-ink placeholder:text-ink-tertiary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink pointer-coarse:min-h-touch"
        />
        <Button
          type="submit"
          variant="primary"
          disabled={!ready}
          why={text.trim() === "" ? "Write something first." : "Make it shorter first."}
          data-testid="send"
        >
          {editing ? "Save" : "Send"}
        </Button>
      </div>
      <p
        id={`${id}-help`}
        aria-live="polite"
        className={cn(
          "flex justify-between gap-2 text-caption text-ink-subtle",
          // On a phone there's no Shift+Enter to tell of, so the line is there only for the count.
          count ? "min-h-4.5" : "sr-only md:not-sr-only md:flex md:min-h-4.5",
        )}
      >
        <span>Enter sends · Shift+Enter for a new line</span>
        {count && <span className={cn("tabular", count.over && "text-danger")}>{count.text}</span>}
      </p>
    </form>
  );
}
