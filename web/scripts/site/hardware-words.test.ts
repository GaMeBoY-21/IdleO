// @vitest-environment node
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { HOST_CARD, HOST_WINDOWS } from "../../src/lib/host-needs";
import { repository, siteContext } from "./context";

const read = (path: string) => readFileSync(repository(path), "utf8").replace(/\s+/g, " ");
const rule = JSON.parse(readFileSync(repository("api/gpu-classes.json"), "utf8")) as {
  minimumComputeCapability: string;
  classesGb: number[];
};

/** Everywhere a person is told which laptops can host. The app's own check reads the rule itself (agent/release/src/cards.rs). */
const DOCS = ["docs/site/faq.md", "docs/site/host-guide.md"];
const LEGAL = ["docs/site/legal/in/terms.md", "docs/site/legal/in/host-terms.md"];
const SCREENS = [
  "web/src/site/pages/Earn.tsx",
  "web/src/features/hosting/AddMachine.tsx",
  "web/src/features/hosting/laptop/LaptopHosting.tsx",
];
const PITCHES = ["web/src/features/hosting/Hosting.tsx", "web/src/features/gpus/KindsTaken.tsx"];
const SETUP = "agent/setup/src/ipc.rs";

describe("which laptops can host", () => {
  it("is said the same way everywhere, and the way api/gpu-classes.json has it", () => {
    // Turing: the GTX 16 series is compute capability 7.5, and so is the oldest RTX. If the rule moves, so must the words.
    expect(rule.minimumComputeCapability).toBe("7.5");
    const memory = `${rule.classesGb[0]} GB or more`;
    expect(HOST_CARD).toMatch(/GTX 16 series or any RTX/);
    expect(HOST_CARD).toContain(memory);
    for (const file of DOCS) {
      expect(read(file), file).toMatch(/GTX 16 series or any RTX cards?, with /);
      expect(read(file), file).toContain(memory);
    }
    for (const file of LEGAL) {
      expect(read(file), file).toContain("NVIDIA GTX 16 series or RTX graphics card");
    }
    for (const file of SCREENS) {
      expect(read(file), file).toMatch(/\bHOST_CARD\b.*\bHOST_CARD\b/);
      expect(read(file), file).toMatch(/\bHOST_WINDOWS\b.*\bHOST_WINDOWS\b/);
    }
    for (const file of PITCHES) {
      expect(read(file), file).toContain("GTX 16 series or any RTX card");
    }
    expect(read("docs/site/host-guide.md")).toContain(HOST_WINDOWS);
    expect(read(SETUP)).toMatch(/IdleO needs a GTX 16[^.]*RTX/);
  });

  it("never leaves out the GTX 16 owners it accepts", () => {
    const context = siteContext(undefined, "https://app.example.invalid", "https://host.example.invalid");
    const pages = [...context.docs, ...context.legal].map((page) => [page.path, page.html ?? ""] as const);
    const files = [...SCREENS, ...PITCHES, SETUP].map((file) => [file, read(file)] as const);
    for (const [name, words] of [...pages, ...files]) {
      expect(words, name).not.toMatch(/NVIDIA RTX (graphics|cards?|laptops?|desktops?|GPUs?)|RTX gaming/i);
    }
  });
});
