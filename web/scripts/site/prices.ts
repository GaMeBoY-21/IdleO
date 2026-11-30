// The price table the public pages show before the API answers (ADR 0029): each GPU memory class's typical range, the
// one the hosts' price suggestion starts from (`scheduling.price-band-defaults` in the control plane's configuration,
// which GET /v1/public/availability also gives as `typicalPricePaisePerHour`). The pages render it at build time, labelled
// "typical", and live figures replace it once they arrive; so a visitor never sees a price still loading.
import { readFileSync } from "node:fs";
import { parse } from "yaml";
import type { HourlyRange } from "../../src/site/pricing.ts";

export function typicalPrices(applicationYaml: string): Record<number, HourlyRange> {
  const config = parse(readFileSync(applicationYaml, "utf8")) as {
    scheduling?: {
      "price-band-defaults"?: Record<string, { "low-paise-per-min": number; "high-paise-per-min": number }>;
    };
  };
  const bands = config.scheduling?.["price-band-defaults"];
  if (!bands || Object.keys(bands).length === 0) {
    throw new Error(`${applicationYaml} has no scheduling.price-band-defaults for the pages' typical prices`);
  }
  return Object.fromEntries(
    Object.entries(bands).map(([gb, band]) => [
      Number(gb),
      { min: band["low-paise-per-min"] * 60, max: band["high-paise-per-min"] * 60 },
    ]),
  );
}
