import { describe, expect, it } from "vitest";
import { scriptAddress } from "./trusted-scripts";

describe("the admin site's script policy", () => {
  it("lets our own scripts and Google's sign-in load, and nothing else", () => {
    expect(scriptAddress("/assets/a.js")).toBe("/assets/a.js");
    expect(scriptAddress("https://apis.google.com/js/api.js?onload=x")).toBe(
      "https://apis.google.com/js/api.js?onload=x",
    );
    for (const refused of [
      "https://apis.google.com.example.com/a.js",
      "https://example.com/a.js",
      "//example.com/a.js",
      "data:text/javascript,alert(1)",
      "blob:https://apis.google.com/1",
    ]) {
      expect([refused, scriptAddress(refused)]).toEqual([refused, null]);
    }
  });
});
