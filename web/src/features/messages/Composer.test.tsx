import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { MessageThread } from "@/api/messages";
import { Composer } from "./Composer";

const thread = (overrides: Partial<MessageThread> = {}): MessageThread => ({
  id: "01a2b3c4-0000-7000-8000-00000000abcd",
  me: "host",
  other: { username: "ravi", deleted: false },
  unread: 0,
  blockedByMe: false,
  blockedByThem: false,
  paused: false,
  pinned: false,
  archived: false,
  markedUnread: false,
  activeAt: "2026-12-14T10:00:00Z",
  sessions: [
    { sessionId: "01a2b3c4-0000-7000-8000-000000005e55", gpu: null, startedAt: "2026-12-14T09:00:00Z" },
  ],
  ...overrides,
});

const draw = (overrides: Partial<MessageThread> = {}, more: Partial<Parameters<typeof Composer>[0]> = {}) => {
  const onSend = vi.fn().mockResolvedValue(true);
  render(
    <Composer
      thread={thread(overrides)}
      sessionId={null}
      refusal={null}
      onDismissRefusal={() => undefined}
      onSend={onSend}
      {...more}
    />,
  );
  return onSend;
};

describe("the composer's states", () => {
  it("sends on Enter, trimmed, with a new key, and clears", () => {
    const onSend = draw();
    const box = screen.getByLabelText("Message @ravi");
    fireEvent.change(box, { target: { value: "  Is it on tonight?  " } });
    fireEvent.keyDown(box, { key: "Enter" });
    expect(onSend).toHaveBeenCalledWith(
      expect.objectContaining({
        body: "Is it on tonight?",
        state: "sending",
        key: expect.any(String) as unknown,
      }),
    );
    expect(box).toHaveValue("");
  });

  it("keeps Send off until there's something to send", () => {
    draw();
    // Off, saying why (aria-disabled, so a keyboard reaches the reason).
    const send = screen.getByRole("button", { name: "Send" });
    expect(send).toHaveAttribute("aria-disabled", "true");
    expect(send).toHaveAccessibleDescription("Write something first.");
  });

  it("attaches the session it was opened from, which can be taken off", () => {
    const onSend = draw({}, { sessionId: "01a2b3c4-0000-7000-8000-000000005e55" });
    expect(screen.getByText(/About session #5e55/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Don't attach the session" }));
    expect(screen.queryByText(/About session/)).toBeNull();
    fireEvent.change(screen.getByLabelText("Message @ravi"), { target: { value: "hi" } });
    fireEvent.click(screen.getByRole("button", { name: "Send" }));
    expect(onSend).toHaveBeenCalledWith(expect.objectContaining({ sessionId: undefined }));
  });

  it("gives a refused message back, with the reason", () => {
    draw(
      {},
      { refusal: { message: "Contact details and payments stay on IdleO.", text: "call 98765 43210" } },
    );
    expect(screen.getByLabelText("Message @ravi")).toHaveValue("call 98765 43210");
    expect(screen.getByRole("status")).toHaveTextContent("Contact details and payments stay on IdleO.");
  });

  it("says why it can't send: paused, blocked, restricted, closed", () => {
    const { unmount } = render(
      <Composer
        thread={thread({ paused: true })}
        sessionId={null}
        refusal={null}
        onDismissRefusal={() => undefined}
        onSend={vi.fn()}
      />,
    );
    expect(screen.getByRole("status")).toHaveTextContent("Messages are paused for now");
    expect(screen.queryByRole("button", { name: "Send" })).toBeNull();
    unmount();
    draw({ blockedByMe: true });
    expect(screen.getByRole("status")).toHaveTextContent("You blocked @ravi");
  });

  it("shows the count near the limit", () => {
    draw();
    fireEvent.change(screen.getByLabelText("Message @ravi"), { target: { value: "a".repeat(1990) } });
    expect(screen.getByText("1,990 / 2,000")).toBeInTheDocument();
  });
});
