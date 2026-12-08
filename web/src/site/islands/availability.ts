import { painted } from "../painted";
import { likelyCountry } from "@/lib/countries";
import { formatMoney } from "@/lib/money";
import { region, setRegion } from "@/lib/region";
import type { PublicAvailability } from "../pricing";

/**
 * Asks GET /v1/public/availability for the pages that show live figures (ADR 0029), once the page has painted and
 * again each minute while it's visible, in the visitor's currency (ADR 0066), which every figure on the page is then written
 * in; their choice of another asks again at once. A failed refresh keeps the last figures and says so, and asks again a minute later.
 * Plain script: nothing of the app is loaded here.
 */
export type Outcome =
  | { kind: "loaded"; data: PublicAvailability }
  | { kind: "stale"; data: PublicAvailability }
  | { kind: "failed" };

const REFRESH_MS = 60_000;
/** The currency the visitor chose, kept for their next visit; until they do, it's their country's. */
const KEY = "idleo.currency";

export function watchAvailability(api: string, onChange: (outcome: Outcome) => void): void {
  let last: PublicAvailability | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let chosen: string | null = null;
  try {
    chosen = localStorage.getItem(KEY);
  } catch {
    // Storage is off: their country's, every time.
  }
  const choice = document.querySelector<HTMLSelectElement>("[data-currency] select")!;
  choice.addEventListener("change", () => {
    chosen = choice.value;
    void load();
    try {
      localStorage.setItem(KEY, chosen);
    } catch {
      // Storage is off: theirs for this visit.
    }
  });

  async function load(): Promise<void> {
    clearTimeout(timer);
    try {
      const asked = chosen;
      const query = asked ? `currency=${asked}` : `country=${likelyCountry()}`;
      const response = await fetch(`${api}/v1/public/availability?${query}`, {
        signal: AbortSignal.timeout(10_000),
      });
      if (!response.ok) {
        throw new Error();
      }
      const answer = (await response.json()) as PublicAvailability;
      if (asked !== chosen) {
        // They chose another while this was on its way: that one's answer is coming.
        return;
      }
      last = answer;
      // Before anything is drawn: the answer's own currency, which is rupees when there's no rate for the one asked for.
      setRegion({ ...region(), currency: last.currency ?? "INR" });
      choice.value = region().currency;
      choice.parentElement!.classList.remove("invisible");
      examples(last);
      onChange({ kind: "loaded", data: last });
    } catch {
      // The figures are still in the currency they were, and the menu says so.
      choice.value = region().currency;
      onChange(last ? { kind: "stale", data: last } : { kind: "failed" });
    }
    timer = setTimeout(() => {
      if (document.visibilityState === "visible") {
        void load();
      } else {
        // Come back to it when the tab does.
        document.addEventListener("visibilitychange", () => void load(), { once: true });
      }
    }, REFRESH_MS);
  }

  // After the first paint, so the page never waits on it.
  void painted.then(load);
}

/**
 * The example panels' figures, drawn in rupees: in the visitor's currency, at the rate the typical prices were converted at, so
 * a page is never in two currencies.
 */
function examples({ classes: [row] }: PublicAvailability): void {
  const { currency } = region();
  // The first size's highest typical price, as the page was built: in rupees.
  const built = document.querySelector<HTMLElement>("[data-built]")?.dataset.built;
  const rate = currency === "INR" ? 1 : row!.typicalPricePaisePerHour.max / Number(built);
  for (const figure of document.querySelectorAll<HTMLElement>("[data-money]")) {
    const amount = Math.ceil(Number(figure.dataset.money) * rate);
    figure.textContent = formatMoney(amount);
    // For the motion build, which counts it up (src/motion/alive.ts).
    figure.dataset.amount = `${amount} ${currency}`;
  }
}

export const timeOfDay = (when: Date): string => when.toLocaleTimeString([], { timeStyle: "short" });
