import { describe, expect, it } from "vitest";
import { safeNext } from "./after-sign-in";

describe("safeNext", () => {
  it("keeps a path in this app", () => {
    expect(safeNext("/sessions/?tab=past")).toBe("/sessions/?tab=past");
    expect(safeNext("/account/")).toBe("/account/");
  });

  it("never follows another site, however its address is spelled", () => {
    // A browser reads a backslash after the first slash as a second slash: "/\evil.example" is "//evil.example".
    for (const next of [
      null,
      "",
      "https://evil.example/",
      "//evil.example/",
      "/\\evil.example/",
      "evil.example",
    ]) {
      expect(safeNext(next)).toBe("/");
    }
  });
});
