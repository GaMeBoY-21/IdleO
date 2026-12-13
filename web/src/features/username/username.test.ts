import { describe, expect, it } from "vitest";
import { verdict } from "./UsernameField";

const answer = (status: "available" | "yours" | "taken" | "reserved" | "invalid", detail?: string) => ({
  name: "asha",
  status,
  detail: detail ?? null,
  suggestions: status === "taken" ? ["asha.k", "asha_21"] : [],
});

describe("what the username box says", () => {
  it("says nothing until something is typed, and asks for three characters before checking", () => {
    expect(verdict("", undefined, false, null)).toBeNull();
    expect(verdict("as", undefined, false, null)).toEqual({
      text: "Use at least 3 characters.",
      problem: false,
    });
    expect(verdict("a".repeat(21), undefined, false, null)?.problem).toBe(true);
  });

  it("waits for the answer, then says it", () => {
    expect(verdict("asha", undefined, true, null)?.text).toBe("Checking…");
    expect(verdict("asha", answer("available"), false, null)).toEqual({
      text: "@asha is free.",
      problem: false,
    });
    expect(verdict("asha", answer("yours"), false, null)?.problem).toBe(false);
    expect(verdict("asha", answer("taken"), false, null)).toEqual({ text: "@asha is taken.", problem: true });
    expect(verdict("idleo", answer("reserved"), false, null)?.problem).toBe(true);
  });

  it("says the server's reason for a name that can't be one", () => {
    expect(verdict("9asha", answer("invalid", "Start with a letter."), false, null)).toEqual({
      text: "Start with a letter.",
      problem: true,
    });
  });
});
