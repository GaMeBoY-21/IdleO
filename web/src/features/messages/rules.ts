import { ApiError } from "@/api/errors";
import { LONGEST, type MessageThread, type ThreadMessage } from "@/api/messages";
import { dayOf } from "@/lib/days";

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
    return line.deleted ? "Message deleted" : "Message removed with its account";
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

/** A message on the person's own screen can be changed for 15 minutes, as the server holds it (ADR 0082). */
export const EDIT_FOR_MS = 15 * 60_000;
/** And deleted for both for an hour. */
export const DELETE_FOR_MS = 60 * 60_000;

export const canEdit = (line: ThreadMessage, now: number) =>
  line.mine && line.kind === "text" && now - Date.parse(line.createdAt) < EDIT_FOR_MS;

export const canDeleteForEveryone = (line: ThreadMessage, now: number) =>
  line.mine && line.kind === "text" && now - Date.parse(line.createdAt) < DELETE_FOR_MS;

/** A tick's state on the person's own message: on its way, or what the server says. */
export type Tick = "sending" | "sent" | "delivered" | "seen";

/** What a tick says in words, for a hover and a screen reader, so it never depends on colour alone. */
export const tickWords: Record<Tick, string> = {
  sending: "Sending",
  sent: "Sent",
  delivered: "Delivered",
  seen: "Seen",
};

/**
 * What to report as seen, if anything: the newest message of theirs that has been on screen, only while the tab is
 * showing and the window has the focus, and only when it's past what's already been reported. Ids are UUIDv7, so a
 * later one sorts later. A conversation marked unread is cleared by reading it again.
 */
export function toMarkSeen(screen: {
  /** The newest of their messages that has been in view, or null. */
  newestInView: string | null;
  readUpTo: string | null | undefined;
  reported: string | null;
  markedUnread: boolean;
  visible: boolean;
  focused: boolean;
}): string | null {
  const { newestInView, readUpTo, reported, markedUnread, visible, focused } = screen;
  if (!newestInView || !visible || !focused) {
    return null;
  }
  if (markedUnread) {
    return reported === newestInView ? null : newestInView;
  }
  const already = [reported, readUpTo ?? null].some((done) => done !== null && newestInView <= done);
  return already ? null : newestInView;
}

/**
 * What a new message does to the view: someone at the foot, or whose own message it is, follows it; someone reading
 * older ones stays where they are and is told how many arrived.
 */
export function onArrival(view: { atFoot: boolean; theirs: number; own: boolean; missed: number }): {
  follow: boolean;
  missed: number;
} {
  if (view.atFoot || view.own) {
    return { follow: true, missed: 0 };
  }
  return { follow: false, missed: view.missed + view.theirs };
}

/** Messages from one side this close together read as one run. */
const RUN_MS = 5 * 60_000;

export type Item =
  | { kind: "day"; key: string; at: string }
  | { kind: "new"; key: string }
  | { kind: "message"; key: string; line: ThreadMessage; first: boolean; last: boolean };

const joins = (before: ThreadMessage, after: ThreadMessage) =>
  before.kind === "text" &&
  after.kind === "text" &&
  before.mine === after.mine &&
  Date.parse(after.createdAt) - Date.parse(before.createdAt) < RUN_MS &&
  dayOf(before.createdAt) === dayOf(after.createdAt);

/**
 * The conversation as it reads: a line at each new day, one where the unread messages start (their first after
 * `unreadAfter`, how far the person had read when it was opened), and each message marked as the first or last of its
 * run.
 */
export function timeline(lines: ThreadMessage[], unreadAfter: string | null | undefined): Item[] {
  const firstNew =
    unreadAfter === undefined
      ? undefined
      : lines.find((line) => !line.mine && line.kind === "text" && line.id > (unreadAfter ?? ""))?.id;
  const items: Item[] = [];
  lines.forEach((line, at) => {
    const before = lines[at - 1];
    const after = lines[at + 1];
    const newDay = !before || dayOf(before.createdAt) !== dayOf(line.createdAt);
    if (newDay) {
      items.push({ kind: "day", key: `day-${line.id}`, at: line.createdAt });
    }
    if (line.id === firstNew) {
      items.push({ kind: "new", key: "new" });
    }
    items.push({
      kind: "message",
      key: line.id,
      line,
      first: newDay || line.id === firstNew || !before || !joins(before, line),
      last: !after || after.id === firstNew || !joins(line, after),
    });
  });
  return items;
}

/** A message's words in parts: plain text, `code` in a line, and ``` blocks ```. Links stay plain text. */
export type Part = { kind: "text" | "code" | "block"; text: string };

export function bodyParts(body: string): Part[] {
  const parts: Part[] = [];
  const marks = /```[^\S\n]*\n?([\s\S]*?)\n?```|`([^`\n]+)`/g;
  let from = 0;
  for (const found of body.matchAll(marks)) {
    if (found.index > from) {
      parts.push({ kind: "text", text: body.slice(from, found.index) });
    }
    parts.push(
      found[1] !== undefined ? { kind: "block", text: found[1] } : { kind: "code", text: found[2] ?? "" },
    );
    from = found.index + found[0].length;
  }
  if (from < body.length) {
    parts.push({ kind: "text", text: body.slice(from) });
  }
  return parts;
}

/** The emoji the composer offers, written by hand: enough for a short chat, with no picker to load. */
export const EMOJI = [
  "😀",
  "😄",
  "😂",
  "🙂",
  "😉",
  "😊",
  "😍",
  "😎",
  "🤔",
  "😅",
  "😴",
  "😢",
  "😭",
  "😡",
  "🤯",
  "🙄",
  "👍",
  "👎",
  "👌",
  "🙏",
  "👏",
  "🤝",
  "💪",
  "👀",
  "❤️",
  "🔥",
  "🎉",
  "✨",
  "✅",
  "❌",
  "⚠️",
  "💯",
  "⏰",
  "⌛",
  "💻",
  "🔌",
  "🔋",
  "📶",
  "🐛",
  "🚀",
] as const;

/** Three first messages for an empty conversation, by the side writing. They fill the box; they never send. */
export const starters = (side: "renter" | "host"): readonly string[] =>
  side === "renter"
    ? [
        "Is your laptop free this evening?",
        "Thanks, the job ran well",
        "Could you keep it plugged in tonight?",
      ]
    : ["Thanks for renting my laptop", "Did your job finish fine?", "My laptop is free this evening"];

/** Which of these conversations match what's typed in the list's filter: by username alone. */
export const matches = (thread: Pick<MessageThread, "other">, typed: string) => {
  const wanted = typed.trim().replace(/^@/, "").toLowerCase();
  return wanted === "" || (thread.other.username?.toLowerCase().includes(wanted) ?? false);
};
