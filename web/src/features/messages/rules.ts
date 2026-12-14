import { ApiError } from "@/api/errors";
import { LONGEST, type MessageThread, type ThreadMessage } from "@/api/messages";

/** From here on the composer shows how many characters are left. */
export const NEAR = 1800;

/** A message's length as people count it, and as the server does: code points, so an emoji is one. */
export const lengthOf = (text: string) => text.replace(/[\uD800-\uDBFF][\uDC00-\uDFFF]/g, "_").length;

/** The count under the composer, once a message is near the limit ("1,950 / 2,000"), or null. */
export function countShown(text: string): { text: string; over: boolean } | null {
  const length = lengthOf(text);
  if (length < NEAR) {
    return null;
  }
  return {
    text: `${length.toLocaleString("en-IN")} / ${LONGEST.toLocaleString("en-IN")}`,
    over: length > LONGEST,
  };
}

/** Whether what's typed can be sent: something besides spaces, and no longer than the limit. */
export const sendable = (text: string) => text.trim() !== "" && lengthOf(text.trim()) <= LONGEST;

/**
 * What a key in the composer does: Enter sends, Shift+Enter starts a new line. Enter while an input method is still
 * composing (Hindi or Japanese being typed) belongs to it, never to us.
 */
export function keyIntent(key: {
  key: string;
  shiftKey: boolean;
  isComposing: boolean;
}): "send" | "newline" | "type" {
  if (key.key !== "Enter" || key.isComposing) {
    return "type";
  }
  return key.shiftKey ? "newline" : "send";
}

/** Whether the person can write in the conversation now, and if not, why. */
export type ComposerState =
  | { kind: "open" }
  | { kind: "paused" }
  | { kind: "restricted"; until: string }
  | { kind: "blocked-by-me" }
  | { kind: "blocked-by-them" }
  | { kind: "closed" };

export function composerState(thread: MessageThread): ComposerState {
  if (thread.other.deleted) {
    return { kind: "closed" };
  }
  if (thread.blockedByMe) {
    return { kind: "blocked-by-me" };
  }
  if (thread.blockedByThem) {
    return { kind: "blocked-by-them" };
  }
  if (thread.restrictedUntil) {
    return { kind: "restricted", until: thread.restrictedUntil };
  }
  if (thread.paused) {
    return { kind: "paused" };
  }
  return { kind: "open" };
}

/**
 * What a failed send means for the message: `refused`, the server said no (contact details, a block, a limit, paused),
 * so the words go back in the composer with the reason; `failed`, the answer never came or the server broke, so the
 * message stays in the conversation, marked, with Retry, which sends it again under the same key.
 */
export function sendFailure(error: unknown): "refused" | "failed" {
  return error instanceof ApiError && error.status >= 400 && error.status < 500 ? "refused" : "failed";
}

/** The other side, as the conversation names them. */
export const otherName = (thread: Pick<MessageThread, "other">) =>
  thread.other.deleted || !thread.other.username ? "Deleted account" : `@${thread.other.username}`;

/** A GPU as people say it: "RTX 4080 Laptop" for "NVIDIA GeForce RTX 4080 Laptop GPU". */
export function gpuName(model: string | null | undefined): string | null {
  if (!model) {
    return null;
  }
  return model
    .replace(/^NVIDIA\s+/i, "")
    .replace(/^GeForce\s+/i, "")
    .replace(/\s+GPU$/i, "")
    .trim();
}

/** A session as a chip names it: its id's last four characters, which differ between sessions (a UUIDv7's first don't). */
export const sessionTag = (sessionId: string) => `#${sessionId.slice(-4)}`;

/** What a line that isn't a message says. */
export function lineNote(line: ThreadMessage): string | null {
  if (line.kind === "renamed") {
    return line.mine ? `You're now @${line.body}` : `They're now @${line.body}`;
  }
  if (line.kind === "erased") {
    return "Message removed with its account";
  }
  return null;
}

/** The list's one line about a conversation: the last message, or how it started. */
export function preview(thread: MessageThread): { note: string } | { typed: string; mine: boolean } {
  const last = thread.lastMessage;
  if (!last) {
    return { note: "No messages yet" };
  }
  const note = lineNote(last);
  if (note) {
    return { note };
  }
  return { typed: last.body.replace(/\s+/g, " "), mine: last.mine };
}
