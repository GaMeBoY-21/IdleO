import type { QuoteState } from "./useQuote";

/** "RTX 3050 Laptop": a card's name without the maker's words, which every one of them has. */
const shortName = (model: string) =>
  model
    .replace(/^NVIDIA\s+/, "")
    .replace(/^GeForce\s+/, "")
    .replace(/\s+GPU$/, "");

/**
 * Under the GPU card, the names of the cards the request may run on (ADR 0085): the match is ours, so any of them, and the
 * renter can see every one before booking. Its line is there before the quote is, so nothing under it moves.
 */
export function CardNames({ quote }: { quote: QuoteState | null }) {
  // A server from before this field, while a release rolls out or back, says nothing here.
  const models = quote?.kind === "quoted" ? ((quote.quote.gpuModels as string[] | undefined) ?? []) : [];
  const names = [...new Set(models.map(shortName))];
  const line = `${names.length === 1 ? "On" : "On one of"}: ${names.slice(0, 3).join(", ")}`;
  const rest = names.slice(3);
  if (rest.length > 0) {
    return (
      <details className="text-caption text-ink-subtle" data-testid="card-names">
        <summary className="cursor-pointer list-none">
          {line} <span className="underline">and {rest.length} more</span>
        </summary>
        {rest.join(", ")}
      </details>
    );
  }
  return (
    <p className="min-h-4.5 text-caption text-ink-subtle" data-testid="card-names">
      {names.length > 0 && line}
    </p>
  );
}
