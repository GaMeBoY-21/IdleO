import { useState } from "react";
import { classesGb, mbPerGb } from "../../../../api/gpu-classes.json";
import { useAskToBeTold, useGpuWait, useStopWaiting } from "@/api/gpus";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { SectionHeader } from "@/components/ui/Headers";
import { Select } from "@/components/ui/Inputs";
import { currencySign, formatMoney, moneyStep, parseMoney } from "@/lib/money";
import { problemMessage } from "@/lib/problems";

/**
 * "Tell me when one is free": one ask, for the memory and the price they set, answered once by email and in the app, and
 * then forgotten. Asking again replaces it.
 */
export function TellMe({ memoryGb }: { memoryGb?: number | undefined }) {
  const wait = useGpuWait(true);
  const ask = useAskToBeTold();
  const stop = useStopWaiting();
  const [gb, setGb] = useState(
    String(classesGb.find((size) => size >= (memoryGb ?? 8)) ?? classesGb[classesGb.length - 1]),
  );
  const [most, setMost] = useState("");
  const typed = parseMoney(most);
  const wrong = most.trim() !== "" && (typed === null || typed < 1);
  const waiting = wait.data?.waitingFor;

  if (wait.data === undefined) {
    return null;
  }
  return (
    <section aria-labelledby="tell-me" className="flex flex-col gap-2" data-testid="tell-me">
      <SectionHeader id="tell-me">Tell me when one is free</SectionHeader>
      {waiting ? (
        <div className="flex flex-wrap items-center gap-x-4 gap-y-2" data-state="waiting">
          <p className="text-small">
            We&apos;ll tell you once, by email and here, when a GPU with{" "}
            {Math.round(waiting.gpuMemoryMb / mbPerGb)} GB or more is free
            {waiting.maxPricePerHour != null && (
              <> at {formatMoney(waiting.maxPricePerHour, waiting.currency)} an hour or less</>
            )}
            .
          </p>
          <Button variant="secondary" busy={stop.isPending} onClick={() => stop.mutate()}>
            Stop waiting
          </Button>
        </div>
      ) : (
        <form
          className="flex flex-wrap items-end gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            if (!wrong) {
              ask.mutate({ gpuMemoryMb: Number(gb) * mbPerGb, maxPricePerHour: typed });
            }
          }}
        >
          <Select label="GPU memory" value={gb} onChange={(event) => setGb(event.target.value)}>
            {classesGb.map((size) => (
              <option key={size} value={size}>
                {size} GB or more
              </option>
            ))}
          </Select>
          <Field
            label={`Most an hour, in ${currencySign()} (optional)`}
            type="number"
            inputMode="decimal"
            step={moneyStep()}
            min={moneyStep()}
            value={most}
            onChange={(event) => setMost(event.target.value)}
          />
          <Button type="submit" variant="secondary" busy={ask.isPending}>
            Tell me
          </Button>
          <p className="basis-full text-caption text-ink-subtle">One email and one notice, then no more.</p>
        </form>
      )}
      {(ask.isError || stop.isError) && (
        <p role="alert" className="text-small text-danger">
          {problemMessage(ask.error ?? stop.error)}
        </p>
      )}
    </section>
  );
}
