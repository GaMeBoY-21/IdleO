import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { jsx, jsxs } from "./jsx-runtime";
import { say, speak } from "./say";

beforeEach(() =>
  speak({
    "Add credit": "Guthaben aufladen",
    "{0} added.": "{0} hinzugefügt.",
    "Pay {0} to {1} now": "Jetzt an {1} zahlen: {0}",
    tomorrow: "morgen",
    "Paused until {0}": "Pausiert bis {0}",
    "Not yet": "",
  }),
);
afterEach(() => speak({}));

describe("the reader's language", () => {
  it("keeps what changes, translates a part that is ours, and leaves the rest in English", () => {
    expect(say("₹500.00 added.")).toBe("₹500.00 hinzugefügt.");
    expect(say("Paused until tomorrow")).toBe("Pausiert bis morgen");
    expect(say("Not yet")).toBe("Not yet");
    expect(say("constructor")).toBe("constructor");
  });

  it("translates what an element shows and says, a sentence with elements in it as one, and never code", () => {
    const amount = jsx("b", { children: "₹5" });
    expect(
      renderToStaticMarkup(jsx("button", { "aria-label": "Add credit", children: " Add credit " })),
    ).toBe('<button aria-label="Guthaben aufladen"> Guthaben aufladen </button>');
    expect(renderToStaticMarkup(jsxs("p", { children: ["Pay ", amount, " to ", "Asha", " now"] }))).toBe(
      "<p>Jetzt an Asha zahlen: <b>₹5</b></p>",
    );
    expect(renderToStaticMarkup(jsx("code", { children: "Add credit" }))).toBe("<code>Add credit</code>");
  });
});
