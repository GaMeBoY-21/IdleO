import { useTypicalPrices } from "@/api/typical-prices";
import { useAfterPaint } from "@/lib/after-first-screen";
import { formatMoneyRange } from "@/lib/money";

/**
 * What a card under 8 GB can expect (ADR 0085), said before the download: it's welcome, it fits fewer jobs and it earns less an
 * hour, with the price we suggest for its size. A price is what renters are asked, never a promise of earnings. The line's
 * room is kept, so the prices arriving move nothing; without them the sentence stands alone.
 */
export function SmallerCards() {
  const prices = useTypicalPrices(useAfterPaint());
  const small = (prices.data?.classes ?? []).filter(({ gpuMemoryGb }) => gpuMemoryGb < 8);
  return (
    <div className="flex flex-col text-small text-ink-subtle" data-testid="smaller-cards">
      <p>4 and 6 GB cards are welcome, but they fit fewer jobs and earn less an hour.</p>
      <p className="min-h-10 tabular md:min-h-5 xl:min-h-10">
        {small.length > 0 &&
          `Suggested price an hour: ${small
            .map(
              ({ gpuMemoryGb, typicalPricePaisePerHour: { min, max } }) =>
                `${formatMoneyRange(min, max, prices.data?.currency)} for ${gpuMemoryGb} GB`,
            )
            .join(", ")}.`}
      </p>
    </div>
  );
}
