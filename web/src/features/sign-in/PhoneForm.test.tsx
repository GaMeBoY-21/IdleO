import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ApiError } from "@/api/errors";
import { AuthError, type PhoneCodeSent } from "@/auth";
import { PhoneForm } from "./PhoneForm";
import { e164, PHONE_MESSAGES } from "./phone-messages";

// Made-up numbers only: nothing here reaches a provider, and no text is ever sent (ADR 0068).
const INDIA = [{ country: "IN", callingCode: "91" }];

function renderForm(send: (phoneNumber: string) => Promise<PhoneCodeSent>, onConfirmed = vi.fn()) {
  render(<PhoneForm countries={INDIA} defaultCountry="IN" send={send} onConfirmed={onConfirmed} />);
  return onConfirmed;
}

async function sendTo(number: string) {
  await userEvent.type(screen.getByLabelText("Phone number"), number);
  await userEvent.click(screen.getByRole("button", { name: "Text me a code" }));
}

describe("the phone form", () => {
  it("sends the number in E.164, busy while it's sending, then asks for the code", async () => {
    let sent: (value: PhoneCodeSent) => void = () => undefined;
    const send = vi.fn(() => new Promise<PhoneCodeSent>((resolve) => (sent = resolve)));
    renderForm(send);
    await sendTo("098765 43210");
    expect(send).toHaveBeenCalledWith("+919876543210");
    expect(screen.getByRole("button", { name: "Text me a code" })).toHaveAttribute("aria-busy", "true");
    sent({ confirm: vi.fn(async () => undefined) });
    expect(await screen.findByLabelText("Code")).toBeInTheDocument();
    expect(screen.getByText("+919876543210")).toBeInTheDocument();
  });

  it("says a wrong code at the code, and signs in with the right one", async () => {
    const confirm = vi.fn(async (code: string) => {
      if (code !== "123456") {
        throw new AuthError("wrong-code");
      }
    });
    const onConfirmed = renderForm(async () => ({ confirm }), vi.fn());
    await sendTo("9876543210");
    await userEvent.type(await screen.findByLabelText("Code"), "111111");
    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));
    expect(await screen.findByText(PHONE_MESSAGES["wrong-code"])).toBeInTheDocument();
    expect(onConfirmed).not.toHaveBeenCalled();
    await userEvent.clear(screen.getByLabelText("Code"));
    await userEvent.type(screen.getByLabelText("Code"), "123456");
    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));
    expect(onConfirmed).toHaveBeenCalledOnce();
  });

  it("says too many tries, from our limits or the provider's", async () => {
    renderForm(async () => {
      throw new ApiError(429, "/problems/rate-limited", null, null);
    });
    await sendTo("9876543210");
    expect(await screen.findByText(PHONE_MESSAGES["too-many-tries"])).toBeInTheDocument();
  });

  it("points to Google or email when the day's codes are used up", async () => {
    renderForm(async () => {
      throw new ApiError(503, "/problems/phone-codes-paused", null, null);
    });
    await sendTo("9876543210");
    expect(await screen.findByText(PHONE_MESSAGES["codes-paused"])).toBeInTheDocument();
  });

  it("says a country isn't open, whether we or the provider's region policy refused it", async () => {
    const send = vi
      .fn<(phoneNumber: string) => Promise<PhoneCodeSent>>()
      .mockRejectedValueOnce(new ApiError(403, "/problems/country-not-open", null, null))
      .mockRejectedValueOnce(new AuthError("region-not-open"));
    renderForm(send);
    await sendTo("+14155550100");
    expect(await screen.findByText(PHONE_MESSAGES["region-not-open"])).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Text me a code" }));
    expect(await screen.findByText(PHONE_MESSAGES["region-not-open"])).toBeInTheDocument();
    expect(send).toHaveBeenCalledWith("+14155550100");
  });

  it("asks for a number before sending anything", async () => {
    const send = vi.fn();
    renderForm(send);
    await userEvent.click(screen.getByRole("button", { name: "Text me a code" }));
    expect(await screen.findByText("Enter your phone number.")).toBeInTheDocument();
    await sendTo("12");
    expect(await screen.findByText(PHONE_MESSAGES["invalid-phone"])).toBeInTheDocument();
    expect(send).not.toHaveBeenCalled();
  });
});

describe("a typed number", () => {
  it("takes the country's code, dropping spaces and a leading 0, or a whole number as typed", () => {
    expect(e164("98765 43210", "91")).toBe("+919876543210");
    expect(e164("0 98765-43210", "91")).toBe("+919876543210");
    expect(e164("+91 98765 43210", "91")).toBe("+919876543210");
    expect(e164("abc", "91")).toBeNull();
  });
});
