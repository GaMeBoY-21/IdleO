import { say } from "virtual:words";
import { likelyCountry } from "@/lib/countries";
import { painted } from "../painted";

/**
 * Where IdleO is open (ADR 0066): asks GET /v1/public/markets once the page has painted, says which countries are, takes them off
 * the form's list, and offers the visitor's own first. The form sends an email address to POST /v1/public/country-waitlist.
 * The names are the page's own, as built.
 */
export function showCountries(): void {
  const root = document.querySelector<HTMLElement>("[data-countries]");
  const api = root?.dataset.api;
  if (!api) {
    return;
  }
  const side = root.dataset.countries as "renting" | "hosting";
  const form = root.querySelector("form")!;
  const country = form.querySelector("select")!;
  const email = form.querySelector("input")!;
  const [open, said] = root.querySelectorAll("[data-role]");
  const call = (path: string, body?: object) =>
    fetch(api + path, {
      method: body && "POST",
      headers: { "Content-Type": "application/json" },
      body: body && JSON.stringify(body),
    });
  form.onsubmit = (event) => {
    event.preventDefault();
    const name = country.selectedOptions[0]!.text;
    void call("/v1/public/country-waitlist", { country: country.value, side, email: email.value })
      .then((response) => response.ok)
      .catch(() => false)
      .then((kept) => {
        const outcome = kept
          ? `We'll email you when it opens in ${name}.`
          : "That didn't work. Check your email and try again.";
        said!.textContent = say(outcome);
      });
  };
  painted
    .then(() => call("/v1/public/markets"))
    .then((response) => response.json())
    .then(({ countries }: { countries: { country: string; renting: boolean; hosting: boolean }[] }) => {
      const names = countries.flatMap((market) => {
        const option = market[side] && country.querySelector(`[value=${market.country}]`);
        if (!option) {
          return [];
        }
        option.remove();
        return [option.textContent];
      });
      open!.textContent = say(`Open now: ${names.join(", ") || "nowhere yet"}.`);
      country.value = likelyCountry();
      if (country.selectedIndex < 0) {
        country.selectedIndex = 0;
      }
      form.classList.remove("invisible");
    })
    // India, as the page was built, and no form: nothing here that can't be done.
    .catch(() => {});
}
