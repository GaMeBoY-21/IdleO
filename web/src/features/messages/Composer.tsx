import { say } from "virtual:words";
import { X } from "lucide-react";
import { useEffect, useId, useRef, useState } from "react";
import type { MessageThread, Outgoing } from "@/api/messages";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Moment } from "@/components/ui/Time";
import { cn } from "@/lib/cn";
import { composerState, countShown, keyIntent, otherName, sendable, sessionTag } from "./rules";

/** A message on its way: shown in the conversation until the server has it, or marked, with Retry, if it never got it. */
export interface Pending extends Outgoing {
  state: "sending" | "failed";
}

/**
 * The composer (ADR 0078): Enter sends, Shift+Enter starts a new line, and the count shows near the 2,000-character
 * limit. A session the person came from ("Message the host" on its page) rides on the next message, as a chip they can
 * take off. When the server refuses (contact details, a block, a limit, the switch), the words come back with the
 * reason. While the conversation can't take messages, it says why instead.
 */
export function Composer({
  thread,
  sessionId,
  refusal,
  onDismissRefusal,
  onSend,
}: {
  thread: MessageThread;
  sessionId: string | null;
  refusal: { message: string; text: string } | null;
  onDismissRefusal: () => void;
  /** Sends; true once it's out of the composer's hands (sent, or kept to retry). */
  onSend: (outgoing: Pending) => Promise<boolean>;
}) {
  const id = useId();
  const [text, setText] = useState("");
  const [about, setAbout] = useState<string | null>(
    sessionId !== null && thread.sessions.some((session) => session.sessionId === sessionId)
      ? sessionId
      : null,
  );
  const box = useRef<HTMLTextAreaElement>(null);
  const state = composerState(thread);

  // A refused message comes back to be changed: its words into the box as the refusal arrives, then the focus.
  const [restored, setRestored] = useState<typeof refusal>(null);
  if (refusal !== restored) {
    setRestored(refusal);
    if (refusal) {
      setText(refusal.text);
    }
  }
  useEffect(() => {
    if (refusal) {
      box.current?.focus();
    }
  }, [refusal]);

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
  const submit = () => {
    if (!ready) {
      return;
    }
    const outgoing: Pending = {
      body: text.trim(),
      sessionId: about ?? undefined,
      key: crypto.randomUUID(),
      state: "sending",
    };
    setText("");
    setAbout(null);
    onDismissRefusal();
    void onSend(outgoing);
  };

  return (
    <form
      className="flex flex-col gap-2 border-t border-hairline px-4 py-4"
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      {refusal && <Banner tone="warning">{refusal.message}</Banner>}
      {about && (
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
        <label htmlFor={id} className="sr-only">
          Message {otherName(thread)}
        </label>
        <textarea
          ref={box}
          id={id}
          rows={2}
          value={text}
          placeholder={say(`Message ${otherName(thread)}`)}
          data-testid="composer"
          aria-describedby={`${id}-count`}
          onChange={(event) => setText(event.target.value)}
          onKeyDown={(event) => {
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
          className="min-h-control flex-1 resize-none rounded-control border border-control bg-canvas px-4 py-2 text-body text-ink placeholder:text-ink-tertiary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink"
        />
        <Button type="submit" variant="primary" disabled={!ready} data-testid="send">
          Send
        </Button>
      </div>
      <p
        id={`${id}-count`}
        aria-live="polite"
        className="flex min-h-4.5 justify-between gap-2 text-caption text-ink-subtle"
      >
        <span>Enter sends · Shift+Enter for a new line</span>
        {count && <span className={cn("tabular", count.over && "text-danger")}>{count.text}</span>}
      </p>
    </form>
  );
}
