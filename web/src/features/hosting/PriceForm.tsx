import { Minus, Plus } from "lucide-react";
import { useId, useState } from "react";
import { KeyValueList } from "@/components/ui/KeyValues";
import type { UseQueryResult } from "@tanstack/react-query";
import { usePriceBand, useSaveListing, type Host, type Listing, type PriceBand } from "@/api/hosting";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { Tile } from "@/components/ui/Tile";
import { gpuName } from "@/lib/gpu";
import {
  KEEP_FREE_MAX,
  KEEP_FREE_MIN,
  TEMP_MAX,
  TEMP_MIN,
  priceSteps,
  stepPrice,
  renterPays,
  youKeep,
} from "@/lib/hosting";
import { formatMoney, formatMoneyRange } from "@/lib/money";
import { problemMessage } from "@/lib/problems";
import { region } from "@/lib/region";

/** What a price falls back to when there's neither a listing nor a suggested band: ₹7.20 an hour, or a few steps. */
const FALLBACK_STEPS = 12;
const DEFAULT_TEMP = 85;
const DEFAULT_KEEP_FREE = 20;

/**
 * The state of a price and limits form: what the person has changed, over what the machine already has, or the middle
 * of the suggested band, or ₹7.20 an hour when there is no band. Shared by a machine's own screen, the last step of adding
 * one, and the approval page of a link (ADR 0032), whose machine isn't a host yet. `noBand`: there's none to ask for (a laptop
 * that reported no GPU), so it's as if the band couldn't be found.
 */
export function useListingDraft(
  listing: Listing | null | undefined,
  band: UseQueryResult<PriceBand>,
  noBand = false,
) {
  const [edits, setEdits] = useState<{ price?: number; temp?: number; keepFree?: string }>({});
  const steps = priceSteps(
    band.data?.currency ?? listing?.currency ?? region().currency,
    band.data?.lowPerHour,
  );
  const bandMiddle = band.data
    ? Math.round((band.data.lowPerHour + band.data.highPerHour) / 2 / steps.step) * steps.step
    : band.isError || noBand
      ? FALLBACK_STEPS * steps.step
      : null;
  const price = edits.price ?? listing?.pricePerHour ?? bandMiddle;
  const temp = edits.temp ?? listing?.gpuTempCapC ?? DEFAULT_TEMP;
  const keepFreeText = edits.keepFree ?? String(listing?.keepFreeGb ?? DEFAULT_KEEP_FREE);
  const keepFree = /^\d{1,4}$/.test(keepFreeText) ? Number(keepFreeText) : null;
  const keepFreeError =
    keepFree === null || keepFree < KEEP_FREE_MIN || keepFree > KEEP_FREE_MAX
      ? `Choose from ${KEEP_FREE_MIN} to ${KEEP_FREE_MAX} GB.`
      : undefined;
  return {
    /** An hour's price, in minor units of the owner's currency. */
    price,
    steps,
    temp,
    keepFreeText,
    keepFree,
    keepFreeError,
    noBand,
    change: (next: typeof edits) => setEdits((current) => ({ ...current, ...next })),
    /** Whether it can be saved: a price is known and the disk to keep free is in range. */
    valid: price !== null && keepFree !== null && keepFreeError === undefined,
  };
}

export type ListingDraft = ReturnType<typeof useListingDraft>;

/** The price, the temperature limit and the disk to keep free, as three tiles. */
export function ListingFields({
  draft,
  band,
  gpuModel,
  onChange,
}: {
  draft: ListingDraft;
  band: UseQueryResult<PriceBand>;
  /** The machine's GPU, for "Other RTX 4080 Laptops charge…"; absent until it has reported one. */
  gpuModel: string | undefined;
  /** Called after a field changes (a form clears its last error). */
  onChange?: () => void;
}) {
  const { price, steps, temp, keepFreeText, keepFreeError } = draft;
  const stepLabel = `${formatMoney(steps.step)} an hour`;
  const tempId = useId();
  const gpu = gpuModel === undefined ? undefined : { model: gpuModel };
  const change = (next: Parameters<typeof draft.change>[0]) => {
    draft.change(next);
    onChange?.();
  };
  const { keep, fee } = price === null ? { keep: 0, fee: 0 } : youKeep(price);
  const gstPercent = band.data?.gstPercent ?? 0;
  return (
    <>
      <Tile as="section" aria-labelledby="price-title" className="flex flex-col gap-4">
        <h2 id="price-title" className="text-small font-semibold text-ink-subtle">
          Your price per hour, charged by the minute
        </h2>
        <div className="flex items-center justify-between gap-4">
          <Button
            variant="ghost"
            aria-label={`Lower the price by ${stepLabel}`}
            data-testid="lower"
            className="size-14 shrink-0 rounded-full p-0"
            disabled={price === null || price <= steps.step}
            onClick={() => price !== null && change({ price: stepPrice(price, -1, steps) })}
          >
            <Minus aria-hidden="true" className="size-5" strokeWidth={2} />
          </Button>
          <output
            aria-live="polite"
            className="block min-w-0 flex-1 text-center text-hero tabular md:text-timer"
          >
            {price === null ? (
              <span role="status" aria-label="Looking up the price" className="mx-auto block w-full">
                <SkeletonLine size="hero" md="timer" width="w-full" />
              </span>
            ) : (
              <>
                <span className="sr-only">Price: </span>
                <Money paise={price} />
                <span className="sr-only"> an hour</span>
              </>
            )}
          </output>
          <Button
            variant="ghost"
            aria-label={`Raise the price by ${stepLabel}`}
            data-testid="raise"
            className="size-14 shrink-0 rounded-full p-0"
            disabled={price === null || price >= steps.max}
            onClick={() => price !== null && change({ price: stepPrice(price, 1, steps) })}
          >
            <Plus aria-hidden="true" className="size-5" strokeWidth={2} />
          </Button>
        </div>
        <KeyValueList
          layout="split"
          className="rounded-control bg-surface-2 px-4 py-4"
          items={[
            [
              <span key="keep" className="font-semibold text-ink">
                You keep
              </span>,
              <Fixed key="keep" width="w-24" loading={price === null}>
                <Money paise={keep} /> an hour
              </Fixed>,
            ],
            [
              "Platform fee (20%)",
              <Fixed key="fee" width="w-16" loading={price === null}>
                <Money paise={fee} />
              </Fixed>,
            ],
            // Always drawn, so nothing moves when the band says whether GST is charged (ADR 0039).
            [
              gstPercent > 0 ? `Renters pay, with ${gstPercent}% GST` : "Renters pay",
              <Fixed key="pays" width="w-24" loading={price === null}>
                <Money paise={renterPays(price ?? 0, gstPercent)} /> an hour
              </Fixed>,
            ],
          ]}
        />
        <p className="min-h-15 text-small text-ink-subtle" role="status">
          {band.data ? (
            band.data.sampleSize >= 3 ? (
              <>
                Other {gpu ? gpuName(gpu.model) : "GPUs like yours"}s charge{" "}
                <span className="tabular">
                  {formatMoneyRange(band.data.lowPerHour, band.data.highPerHour)}
                </span>{" "}
                an hour. A lower price gets picked more often.
              </>
            ) : (
              <>
                Hosts with a GPU like yours usually charge{" "}
                <span className="tabular">
                  {formatMoneyRange(band.data.lowPerHour, band.data.highPerHour)}
                </span>{" "}
                an hour. A lower price gets picked more often.
              </>
            )
          ) : band.isError || draft.noBand ? (
            "We suggest a price once the host app connects. Lower prices get picked more often."
          ) : (
            "Looking up what others charge…"
          )}
        </p>
      </Tile>

      <Tile as="section" aria-label="Temperature limit" className="flex flex-col gap-2">
        <div className="flex items-baseline justify-between gap-4">
          <label htmlFor={`${tempId}-range`} className="text-small font-semibold">
            Pause above this temperature
          </label>
          <output htmlFor={`${tempId}-range`} className="text-card font-semibold tabular">
            {temp}°C
          </output>
        </div>
        <input
          id={`${tempId}-range`}
          type="range"
          min={TEMP_MIN}
          max={TEMP_MAX}
          step={1}
          value={temp}
          onChange={(event) => change({ temp: Number(event.target.value) })}
          className="h-touch w-full accent-volt"
          aria-describedby={`${tempId}-help`}
        />
        <div className="flex justify-between text-caption text-ink-subtle tabular" aria-hidden="true">
          <span>{TEMP_MIN}°C</span>
          <span>{TEMP_MAX}°C</span>
        </div>
        <p id={`${tempId}-help`} className="text-small text-ink-subtle">
          The session saves a checkpoint and pauses if your GPU gets hotter. Paused minutes aren&apos;t
          charged.
        </p>
      </Tile>

      <Tile as="section" aria-label="Disk to keep free" className="flex flex-col gap-2">
        <Field
          label="Keep free on my disk (GB)"
          name="keepFree"
          inputMode="numeric"
          value={keepFreeText}
          onChange={(event) => change({ keepFree: event.target.value })}
          error={keepFreeError}
          hint="A session is only offered if its files fit beside this."
          autoComplete="off"
        />
        <p className="text-small text-ink-subtle">One session at a time, so your laptop stays usable.</p>
      </Tile>
    </>
  );
}

/**
 * A machine's price and limits (docs/design/hosting/price-phone.html), shared by its own screen and the last step of
 * adding one: the price in steps, what the owner keeps of it, the range others charge, the temperature it
 * stops at, the disk kept free, and that it takes one session at a time. Prices are an hour's, on screen and in
 * the API, in whole minor units of the owner's currency (ADR 0066).
 */
export function PriceForm({
  host,
  saveLabel = "Save",
  onSaved,
}: {
  host: Host;
  saveLabel?: string;
  onSaved: () => void;
}) {
  const band = usePriceBand(host.id);
  const save = useSaveListing(host.id);
  const draft = useListingDraft(host.listing, band);
  const gpu = host.gpus.find((candidate) => !candidate.gone);
  const { price, temp, keepFree } = draft;

  // While the suggested price is looked up the form is drawn whole, its figures as skeleton lines of their own height, so
  // nothing moves when they arrive.
  return (
    <form
      className="flex flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (draft.valid && price !== null && keepFree !== null) {
          save.mutate(
            {
              pricePerHour: price,
              gpuTempCapC: temp,
              keepFreeGb: keepFree,
            },
            { onSuccess: onSaved },
          );
        }
      }}
    >
      <ListingFields draft={draft} band={band} gpuModel={gpu?.model} onChange={() => save.reset()} />
      {save.isError && <Banner tone="danger">{problemMessage(save.error)}</Banner>}
      <Button
        type="submit"
        data-testid="save"
        large
        block
        busy={save.isPending}
        disabled={price === null || !draft.valid}
        why="Set a price and how much disk to keep free, as each field asks."
      >
        {saveLabel}
      </Button>
    </form>
  );
}

/** A figure in a box of its own width, so it never moves as it arrives; a placeholder line while it hasn't. */
function Fixed({ width, loading, children }: { width: string; loading: boolean; children: React.ReactNode }) {
  return (
    <span className={`inline-block text-end tabular ${width}`}>
      {loading ? <SkeletonLine size="small" width="w-full" /> : children}
    </span>
  );
}
