// @vitest-environment node
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { formatEstimate, formatMoney, formatMoneyRange, formatShort, moneyInput, parseMoney } from "./money";

describe("formatMoney", () => {
  it("formats zero and small amounts with two paise digits", () => {
    expect(formatMoney(0)).toBe("₹0.00");
    expect(formatMoney(1)).toBe("₹0.01");
    expect(formatMoney(6)).toBe("₹0.06");
    expect(formatMoney(99)).toBe("₹0.99");
    expect(formatMoney(100)).toBe("₹1.00");
  });

  it("groups thousands, lakhs and crores the Indian way", () => {
    expect(formatMoney(49_994)).toBe("₹499.94");
    expect(formatMoney(50_000)).toBe("₹500.00");
    expect(formatMoney(123_456)).toBe("₹1,234.56");
    expect(formatMoney(12_345_678)).toBe("₹1,23,456.78");
    expect(formatMoney(100_000_000)).toBe("₹10,00,000.00");
    expect(formatMoney(1_000_000_000)).toBe("₹1,00,00,000.00");
    expect(formatMoney(123_456_789_012)).toBe("₹1,23,45,67,890.12");
  });

  it("shows a negative amount with a true minus sign", () => {
    expect(formatMoney(-250)).toBe("−₹2.50");
    expect(formatMoney(-12_345_678)).toBe("−₹1,23,456.78");
  });

  it("takes bigints beyond the safe integer range exactly", () => {
    expect(formatMoney(9_007_199_254_740_993n)).toBe("₹9,00,71,99,25,47,409.93");
  });

  it("refuses anything that isn't a whole number of paise", () => {
    expect(() => formatMoney(1.5)).toThrow(RangeError);
    expect(() => formatMoney(0.1 + 0.2)).toThrow(RangeError);
    expect(() => formatMoney(Number.NaN)).toThrow(RangeError);
    expect(() => formatMoney(Number.POSITIVE_INFINITY)).toThrow(RangeError);
    expect(() => formatMoney(2 ** 53)).toThrow(RangeError);
  });
});

describe("rupees typed by the renter", () => {
  it("are read as text, exactly, into paise", () => {
    expect(parseMoney("500")).toBe(50_000);
    expect(parseMoney("7.2")).toBe(720);
    expect(parseMoney(" 0.07 ")).toBe(7);
    expect(parseMoney("1,000")).toBeNull();
    expect(parseMoney("1.005")).toBeNull();
    expect(parseMoney("-1")).toBeNull();
    expect(parseMoney("")).toBeNull();
  });
});

describe("money in other currencies", () => {
  it("has every digit its currency has, and its sign", () => {
    expect(formatMoney(123_456_789, "USD")).toBe("$1,234,567.89");
    expect(formatMoney(5, "JPY")).toBe("¥5");
    expect(formatMoney(1_250, "BHD")).toBe("BHD\u00a01.250");
    expect(formatMoney(-250, "EUR")).toBe("−€2.50");
    expect(formatMoneyRange(18, 24, "USD")).toBe("$0.18–0.24");
  });

  it("is typed with as many digits as it has", () => {
    expect(parseMoney("7.20", "USD")).toBe(720);
    expect(parseMoney("7.2", "JPY")).toBeNull();
    expect(parseMoney("7", "JPY")).toBe(7);
    expect(parseMoney("1.25", "BHD")).toBe(1_250);
    expect(moneyInput(1_250, "BHD")).toBe("1.250");
    expect(moneyInput(7, "JPY")).toBe("7");
  });

  it("is short without its minor digits when they're zero", () => {
    expect(formatShort(50_000)).toBe("₹500");
    expect(formatShort(1_250)).toBe("₹12.50");
    expect(formatShort(1_00_000)).toBe("₹1,000");
    expect(formatShort(1_000, "USD")).toBe("$10");
    expect(formatShort(500, "JPY")).toBe("¥500");
  });

  it("keeps an estimate's cents where a unit is worth ninety rupees", () => {
    expect(formatEstimate(18 * 45, 24 * 45, 60, "USD")).toBe("≈ $0.14–0.18");
    expect(formatEstimate(720 * 45, 1_080 * 45, 60)).toBe("≈ ₹5–8");
  });
});

describe("formatMoneyRange", () => {
  it("writes the rupee sign once, and one figure when the ends meet", () => {
    expect(formatMoneyRange(720, 1_080)).toBe("₹7.20–10.80");
    expect(formatMoneyRange(720, 720)).toBe("₹7.20");
    expect(formatMoneyRange(99_000, 1_20_000)).toBe("₹990.00–1,200.00");
  });
});

describe("formatEstimate", () => {
  it("rounds each end to the nearest whole rupee", () => {
    // 45 minutes at 12 to 18 paise a minute: ₹5.40 to ₹8.10.
    expect(formatEstimate(540, 810)).toBe("≈ ₹5–8");
    expect(formatEstimate(450, 849)).toBe("≈ ₹5–8");
    expect(formatEstimate(1_23_450, 2_00_000)).toBe("≈ ₹1,235–2,000");
  });

  it("gives one figure when both ends round alike, and says when it's under a rupee", () => {
    expect(formatEstimate(540, 549)).toBe("≈ ₹5");
    expect(formatEstimate(0, 49)).toBe("under ₹1");
    expect(formatEstimate(10, 150)).toBe("≈ ₹1–2");
  });

  it("refuses what isn't whole paise, low to high", () => {
    expect(() => formatEstimate(5.5, 10)).toThrow(RangeError);
    expect(() => formatEstimate(10, 5)).toThrow(RangeError);
  });
});

describe("formatMoney and the control plane's MoneyText", () => {
  it("write every case in api/money-format.json alike, so an email and a screen show one figure", () => {
    const { cases } = JSON.parse(
      readFileSync(new URL("../../../api/money-format.json", import.meta.url), "utf8"),
    ) as { cases: { minorUnits: number; currency: string; text: string }[] };
    expect(cases.length).toBeGreaterThan(10);
    for (const { minorUnits, currency, text } of cases) {
      expect(formatMoney(minorUnits, currency), `${minorUnits} ${currency}`).toBe(text);
    }
  });
});
