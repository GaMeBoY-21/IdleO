import { describe, expect, it } from "vitest";
import { securityTxt, SECURITY_TXT_LIFE_DAYS } from "./security-txt";

describe("security.txt", () => {
  const now = new Date("2026-11-29T10:00:00.000Z");

  it("says where to write and where the policy is, in RFC 9116's fields", () => {
    const text = securityTxt({
      contact: "security@idleo.in",
      policy: "https://idleo.in/security/",
      canonical: "https://idleo.in/.well-known/security.txt",
      now,
    });
    expect(text.split("\n")).toEqual([
      "Contact: mailto:security@idleo.in",
      "Expires: 2027-09-25T10:00:00Z",
      "Policy: https://idleo.in/security/",
      "Preferred-Languages: en",
      "Canonical: https://idleo.in/.well-known/security.txt",
      "",
    ]);
  });

  it("runs out inside a year, as the RFC asks", () => {
    expect(SECURITY_TXT_LIFE_DAYS).toBeLessThan(365);
    expect(
      securityTxt({ contact: "security@idleo.in", policy: "https://idleo.in/security/", now }),
    ).not.toContain("Canonical:");
  });
});
