import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { Ticks } from "./Tick";

describe("the ticks", () => {
  it.each([
    ["sending", "Sending"],
    ["sent", "Sent"],
    ["delivered", "Delivered"],
    ["seen", "Seen"],
  ] as const)("says %s in words, not by colour alone", (state, words) => {
    render(<Ticks state={state} />);
    const tick = screen.getByRole("img", { name: words });
    expect(tick.dataset.state).toBe(state);
    expect(tick.classList.contains("text-live")).toBe(state === "seen");
  });

  it("says when it was seen, where that's known", () => {
    render(<Ticks state="seen" seenAt="2026-12-14T10:00:00Z" />);
    expect(screen.getByRole("img").getAttribute("aria-label")).toMatch(/^Seen \d/);
  });
});
