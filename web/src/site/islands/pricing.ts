import { showCountries } from "./countries";
import { livePrices } from "./prices";

/** The pricing and Rent pages' live figures (ADR 0029), and where renting is open (ADR 0066). */
const root = document.querySelector<HTMLElement>("[data-live-prices]");
if (root) {
  livePrices(root);
}
showCountries();
