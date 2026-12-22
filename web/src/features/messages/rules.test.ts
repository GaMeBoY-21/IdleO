import { describe, expect, it } from "vitest";
import { ApiError } from "@/api/errors";
import type { MessageThread, ThreadMessage } from "@/api/messages";
import {
  composerState,
  countShown,
  gpuName,
  keyIntent,
  lengthOf,
  lineNote,
  onArrival,
  otherName,
  preview,
  sendFailure,
  sendable,
  sessionTag,
  bodyParts,
  canDeleteForEveryone,
  canEdit,
  timeline,
  toMarkSeen,
} from "./rules";

const thread = (overrides: Partial<MessageThread> = {}): MessageThread => ({
  id: "01a2b3c4-0000-7000-8000-00000000abcd",
  me: "renter",
  other: { username: "asha", deleted: false },
  gpu: "NVIDIA GeForce RTX 4080 Laptop GPU",
  unread: 0,
  blockedByMe: false,
  blockedByThem: false,
  paused: false,
  pinned: false,
  archived: false,
  markedUnread: false,
  activeAt: "2026-12-14T10:00:00Z",
  sessions: [],
  ...overrides,
});

const line = (overrides: Partial<ThreadMessage> = {}): ThreadMessage => ({
  id: "01a2b3c4-0000-7000-8000-000000000001",
  mine: false,
  kind: "text",
  body: "Hello",
  createdAt: "2026-12-14T10:00:00Z",
  deleted: false,
  reactions: [],
  ...overrides,
});

describe("the composer", () => {
  it("counts as the server does, an emoji as one, and shows the count only near the limit", () => {
    expect(lengthOf("नमस्ते 👋")).toBe(8);
    expect(countShown("a".repeat(1799))).toBeNull();
    expect(countShown("a".repeat(1950))).toEqual({ text: "1,950 / 2,000", over: false });
    expect(countShown("a".repeat(2001))?.over).toBe(true);
  });

  it("sends something besides spaces, up to the limit", () => {
    expect(sendable("   ")).toBe(false);
    expect(sendable("  hi  ")).toBe(true);
    expect(sendable("😀".repeat(2000))).toBe(true);
    expect(sendable("a".repeat(2001))).toBe(false);
  });

  it("sends on Enter, adds a line on Shift+Enter, and leaves Enter to an input method that's composing", () => {
    expect(keyIntent({ key: "Enter", shiftKey: false, isComposing: false })).toBe("send");
    expect(keyIntent({ key: "Enter", shiftKey: true, isComposing: false })).toBe("newline");
    expect(keyIntent({ key: "Enter", shiftKey: false, isComposing: true })).toBe("type");
    expect(keyIntent({ key: "a", shiftKey: false, isComposing: false })).toBe("type");
  });

  it("says why a conversation can't take a message, the account's own state first", () => {
    expect(composerState(thread())).toEqual({ kind: "open" });
    expect(composerState(thread({ paused: true }))).toEqual({ kind: "paused" });
    expect(composerState(thread({ restrictedUntil: "2026-12-20T00:00:00Z", paused: true }))).toEqual({
      kind: "restricted",
      until: "2026-12-20T00:00:00Z",
    });
    expect(composerState(thread({ blockedByThem: true, paused: true }))).toEqual({ kind: "blocked-by-them" });
    expect(composerState(thread({ blockedByMe: true, blockedByThem: true }))).toEqual({
      kind: "blocked-by-me",
    });
    expect(composerState(thread({ other: { deleted: true }, blockedByMe: true }))).toEqual({
      kind: "closed",
    });
  });

  it("gives a refused message back to change, and keeps one that never got an answer to retry", () => {
    expect(
      sendFailure(ApiError.of(422, { type: "/problems/message-holds-contact-details", status: 422 })),
    ).toBe("refused");
    expect(sendFailure(ApiError.of(429, { type: "/problems/too-many-messages", status: 429 }))).toBe(
      "refused",
    );
    expect(sendFailure(ApiError.of(503, { type: "/problems/paused", status: 503 }))).toBe("failed");
    expect(sendFailure(new TypeError("Failed to fetch"))).toBe("failed");
  });
});

describe("the thread", () => {
  it("names the other side by username, or as a deleted account", () => {
    expect(otherName(thread())).toBe("@asha");
    expect(otherName(thread({ other: { deleted: true } }))).toBe("Deleted account");
  });

  it("names the GPU as people say it, and a session by its id's end", () => {
    expect(gpuName("NVIDIA GeForce RTX 4080 Laptop GPU")).toBe("RTX 4080 Laptop");
    expect(gpuName(null)).toBeNull();
    expect(sessionTag("01a2b3c4-0000-7000-8000-00000000abcd")).toBe("#abcd");
  });

  it("shows a rename and an erased message as notes, never as messages", () => {
    expect(lineNote(line({ kind: "renamed", body: "asha.k" }))).toBe("They're now @asha.k");
    expect(lineNote(line({ kind: "renamed", body: "me.now", mine: true }))).toBe("You're now @me.now");
    expect(lineNote(line({ kind: "erased", body: "" }))).toBe("Message removed with its account");
    expect(lineNote(line())).toBeNull();
  });

  it("previews the last message on one line, saying when it's yours", () => {
    expect(preview(thread())).toEqual({ note: "No messages yet" });
    expect(preview(thread({ lastMessage: line({ body: "See you\nat 9" }) }))).toEqual({
      typed: "See you at 9",
      mine: false,
    });
    expect(preview(thread({ lastMessage: line({ body: "Thanks", mine: true }) }))).toEqual({
      typed: "Thanks",
      mine: true,
    });
  });
});

const at = (suffix: number) => `01a2b3c4-0000-7000-8000-00000000000${suffix}`;

describe("seen", () => {
  const onScreen = {
    newestInView: at(3),
    readUpTo: at(2),
    reported: null,
    markedUnread: false,
    visible: true,
    focused: true,
  };

  it("is said only for what's on screen, in a tab that's showing and a window with the focus", () => {
    expect(toMarkSeen(onScreen)).toBe(at(3));
    expect(toMarkSeen({ ...onScreen, visible: false })).toBeNull();
    expect(toMarkSeen({ ...onScreen, focused: false })).toBeNull();
    expect(toMarkSeen({ ...onScreen, newestInView: null })).toBeNull();
  });

  it("only moves forward: scrolling up over older ones says nothing, and nothing is said twice", () => {
    expect(toMarkSeen({ ...onScreen, newestInView: at(1) })).toBeNull();
    expect(toMarkSeen({ ...onScreen, reported: at(3) })).toBeNull();
    expect(toMarkSeen({ ...onScreen, readUpTo: null })).toBe(at(3));
  });

  it("takes the mark off a conversation marked unread once it's read again", () => {
    expect(toMarkSeen({ ...onScreen, readUpTo: at(3), markedUnread: true })).toBe(at(3));
    expect(toMarkSeen({ ...onScreen, markedUnread: true, reported: at(3) })).toBeNull();
  });
});

describe("the view as messages arrive", () => {
  it("follows someone at the foot, and their own message from anywhere", () => {
    expect(onArrival({ atFoot: true, theirs: 1, own: false, missed: 0 })).toEqual({
      follow: true,
      missed: 0,
    });
    expect(onArrival({ atFoot: false, theirs: 0, own: true, missed: 2 })).toEqual({
      follow: true,
      missed: 0,
    });
  });

  it("leaves someone reading older ones where they are, and counts what they haven't seen", () => {
    expect(onArrival({ atFoot: false, theirs: 1, own: false, missed: 2 })).toEqual({
      follow: false,
      missed: 3,
    });
  });
});

describe("the conversation as it reads", () => {
  it("marks each day, the first unread message, and runs from one side", () => {
    const items = timeline(
      [
        line({ id: at(1), mine: true, createdAt: "2026-12-13T10:00:00Z" }),
        line({ id: at(2), createdAt: "2026-12-14T10:00:00Z" }),
        line({ id: at(3), createdAt: "2026-12-14T10:01:00Z" }),
        line({ id: at(4), createdAt: "2026-12-14T11:00:00Z" }),
      ],
      at(2),
    );
    expect(items.map((item) => item.kind)).toEqual([
      "day",
      "message",
      "day",
      "message",
      "new",
      "message",
      "message",
    ]);
    expect(items.flatMap((item) => (item.kind === "message" ? [[item.first, item.last]] : []))).toEqual([
      [true, true],
      [true, true],
      [true, true],
      [true, true],
    ]);
    const run = timeline(
      [line({ id: at(1) }), line({ id: at(2), createdAt: "2026-12-14T10:02:00Z" })],
      undefined,
    );
    expect(run.flatMap((item) => (item.kind === "message" ? [[item.first, item.last]] : []))).toEqual([
      [true, false],
      [false, true],
    ]);
  });

  it("shows code apart, and leaves links as plain words", () => {
    expect(bodyParts("run `nvidia-smi` at https://example.com")).toEqual([
      { kind: "text", text: "run " },
      { kind: "code", text: "nvidia-smi" },
      { kind: "text", text: " at https://example.com" },
    ]);
    expect(bodyParts("```\nTraceback\n  line 2\n```")).toEqual([
      { kind: "block", text: "Traceback\n  line 2" },
    ]);
  });

  it("offers a change for 15 minutes and deleting for both for an hour, on one's own only", () => {
    const sent = Date.parse("2026-12-14T10:00:00Z");
    const own = line({ mine: true });
    expect(canEdit(own, sent + 14 * 60_000)).toBe(true);
    expect(canEdit(own, sent + 16 * 60_000)).toBe(false);
    expect(canDeleteForEveryone(own, sent + 59 * 60_000)).toBe(true);
    expect(canDeleteForEveryone(own, sent + 61 * 60_000)).toBe(false);
    expect(canEdit(line(), sent)).toBe(false);
    expect(canDeleteForEveryone(line(), sent)).toBe(false);
  });
});
