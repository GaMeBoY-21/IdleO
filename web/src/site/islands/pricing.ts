import { livePrices } from "./prices";

/** The pricing and Rent pages' live figures (ADR 0029): src/site/islands/prices.ts fills them. */
const root = document.querySelector<HTMLElement>("[data-live-prices]");
if (root) {
  livePrices(root);
}
