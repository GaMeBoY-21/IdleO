import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "@/api/errors";
import { data } from "@/test/fixtures";
import { defaultValues, toRequest, valuesFrom, vramToAsk, type Uploads } from "./form";
import { RentButton } from "./RentButton";
import type { Quote, QuoteState } from "./useQuote";
import { readyUpload } from "@/features/upload/useUploads";

vi.mock("@/api/top-ups", async (original) => ({
  ...(await original<typeof import("@/api/top-ups")>()),
  useTopUps: () => "open",
}));

const fineTune = data.templateList.find((template) => template.id === "qlora-finetune")!;
const GIB = 1024 ** 3;
/** The GPU picked, at the price the renter saw. */
const gpu = { id: "01a1a000-0000-4000-8000-000000000001", pricePerHour: 1_080 };

const quote = (overrides: Partial<Quote> = {}): QuoteState => ({
  kind: "quoted",
  quote: {
    holdPaise: 540,
    availablePaise: 46_212,
    enoughCredit: true,
    hostsFitNow: 3,
    pricePaisePerMin: { min: 15, max: 18 },
    ceilingPaisePerMin: 18,
    pricePerHour: { min: 900, max: 1_080 },
    ceilingPerHour: 1_080,
    currency: "INR",
    vramNeededMb: 12_000,
    gpuModels: ["NVIDIA GeForce RTX 4080 Laptop GPU"],
    ...overrides,
  },
});
const model = (bytes: number) => readyUpload("m1", "my-llm", bytes, 4);
const nothing: Uploads = { model: null, data: null };

describe("the request", () => {
  it("asks for the GPU picked, at the price the renter saw, and to move it if its laptop goes away", () => {
    const values = defaultValues(fineTune);
    const request = toRequest(fineTune, values, nothing, gpu);
    expect(request).toMatchObject({ gpu: gpu.id, gpuPricePerHour: 1_080, ifLost: "move" });
    // The server takes one or the other, never a ceiling beside a picked GPU.
    expect(request).not.toHaveProperty("maxPricePerHour");
    expect(toRequest(fineTune, { ...values, ifLost: "never" }, nothing, gpu).ifLost).toBe("stop");
  });

  it("starts at the preset's default, its parameters set, and the template's default budget chip", () => {
    const values = defaultValues(fineTune);
    expect(values.presets).toEqual({ thoroughness: "standard" });
    expect(values.params.epochs).toBe("3");
    expect(values.budget).toBe("100.00");
    expect(values.otherBudget).toBe(false);
  });

  it("sends each input by name: a ready upload, or a link; never one still going", () => {
    const values = defaultValues(fineTune);
    values.inputs.data = { how: "link", url: " https://example.com/chats.jsonl " };
    const going = { ...model(GIB), progress: { ...model(GIB).progress, phase: "uploading" as const } };
    expect(toRequest(fineTune, values, { model: going, data: null }, gpu).inputs).toEqual({
      data: { url: "https://example.com/chats.jsonl" },
    });
    expect(toRequest(fineTune, values, { model: model(GIB), data: null }, gpu).inputs).toEqual({
      model: { uploadId: "m1" },
      data: { url: "https://example.com/chats.jsonl" },
    });
  });

  it("asks for the GPU memory the model's size needs, a class up, while it's still uploading", () => {
    const values = defaultValues(fineTune);
    // 2,048 + 700 x 14.2 = 11,988 MB: the 12 GB class.
    expect(vramToAsk(fineTune, values, { model: model(Math.round(14.2 * GIB)), data: null })).toBe(12_000);
    // A small model still needs the template's least, rounded up to a class: 8 GB.
    expect(vramToAsk(fineTune, values, { model: model(GIB), data: null })).toBe(8_000);
    // A link's size isn't known: the template's least.
    values.inputs.model = { how: "link", url: "https://huggingface.co/me/model" };
    expect(vramToAsk(fineTune, values, nothing)).toBe(6_144);
  });

  it("fills Run again from the session: its preset, inputs, budget and answers", () => {
    const session = { ...data.running, presets: { thoroughness: "thorough" }, maxSpendPaise: 7_500 };
    const values = valuesFrom(fineTune, session);
    expect(values.presets).toEqual({ thoroughness: "thorough" });
    expect(values.inputs).toEqual({ model: { how: "files", url: "" }, data: { how: "files", url: "" } });
    expect(values).toMatchObject({ budget: "75.00", otherBudget: true });
  });
});

describe("Rent this GPU", () => {
  const button = (props: Partial<Parameters<typeof RentButton>[0]>) =>
    render(
      <RentButton
        quote={quote()}
        uploadingPercent={null}
        blocked={null}
        busy={false}
        error={null}
        onRent={() => undefined}
        queued={false}
        onUnqueue={() => undefined}
        laptop
        {...props}
      />,
    );

  it("says what's held and what the renter has, from the quote", () => {
    button({});
    expect(screen.getByRole("button", { name: "Rent this GPU" })).toBeEnabled();
    expect(screen.getByText(/is held while it runs/)).toHaveTextContent(
      "₹5.40 is held while it runs. You have ₹462.12.",
    );
  });

  it("waits for the uploads, saying how far they've got", () => {
    button({ uploadingPercent: 64 });
    // It says why it waits, so it stays focusable: off by aria-disabled, the reason its description.
    expect(screen.getByRole("button", { name: "Waiting for your upload… 64%" })).toHaveAttribute(
      "aria-disabled",
      "true",
    );
  });

  it("offers the fix when credit is short: Add credit, back to this booking, with both figures", () => {
    button({ quote: quote({ enoughCredit: false, availablePaise: 300 }) });
    expect(screen.queryByRole("button", { name: "Rent this GPU" })).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Add ₹2.40 credit" })).toHaveAttribute(
      "href",
      expect.stringMatching(/^\/credit\/\?next=/),
    );
    expect(screen.getByText(/is held while it runs/)).toHaveTextContent(
      "₹5.40 is held while it runs, and you have ₹3.00. You need ₹2.40 more, or a lower budget.",
    );
  });

  it("can't be pressed once its GPU went, for a dearer price not agreed to, or a model too big for it", () => {
    for (const blocked of ["gone", "price", "too-big"] as const) {
      const { unmount } = button({ blocked });
      expect(screen.getByTestId("request")).toHaveAttribute("aria-disabled", "true");
      unmount();
    }
  });

  it("can be pressed with answers still to give, which points at them", () => {
    const refused = new ApiError(400, "/problems/validation-failed", null, null, [
      { field: "params.epochs", detail: "must be at least 1" },
    ]);
    button({ quote: { kind: "error", error: refused } });
    expect(screen.getByRole("button", { name: "Rent this GPU" })).toBeEnabled();
    expect(screen.getByText(/Answer the questions/)).toBeInTheDocument();
  });
});
