import { useQueryClient } from "@tanstack/react-query";
import { useLocation } from "wouter";
import { gpuKeys, useGpus } from "@/api/gpus";
import { AppLink } from "@/components/ui/AppLink";
import { Button, buttonClasses } from "@/components/ui/Button";
import { useRequest } from "@/features/book/useRequest";
import { gpuName } from "@/lib/gpu";
import { gpusHref } from "@/lib/gpu-links";
import { formatMoney } from "@/lib/money";
import { problemMessage } from "@/lib/problems";
import { sampleLabel } from "./sample-template";

/**
 * The sample job in one click, on the cheapest GPU that's free and can run it, named with its price beside the button: the
 * renter gets that one at that price, or is told it went (ADR 0087). Rented as the CUDA test's template has it, its own usual
 * budget the spending cap. With none free, the way to the GPUs.
 */
export function SampleJob({
  templateId,
  budgetPaise,
  primary = false,
}: {
  templateId: string;
  budgetPaise: number;
  /** The screen's one primary: a new renter's Home, where this is the next step. */
  primary?: boolean;
}) {
  const [, navigate] = useLocation();
  const client = useQueryClient();
  const cheapest = useGpus({ free: true, sort: "price", limit: 1, templateId });
  const gpu = cheapest.data?.gpus[0];
  const request = useRequest(
    { templateId, maxSpendPaise: budgetPaise, gpu: gpu?.id, gpuPricePerHour: gpu?.pricePerHour },
    (session) => navigate(`/session/?id=${session.id}`),
  );
  const variant = primary ? "primary" : "secondary";
  if (cheapest.data && !gpu) {
    return (
      <span className="flex flex-col items-start gap-1">
        <AppLink href={gpusHref({ template: templateId })} className={buttonClasses("secondary")}>
          See the GPUs
        </AppLink>
        <span className="text-caption text-ink-subtle">No GPU is free just now.</span>
      </span>
    );
  }
  return (
    <span className="flex flex-col items-start gap-1">
      <Button
        variant={variant}
        busy={request.isPending}
        disabled={!gpu}
        onClick={() =>
          request.mutate(undefined, {
            onError: () => void client.invalidateQueries({ queryKey: gpuKeys.lists }),
          })
        }
      >
        {sampleLabel(budgetPaise)}
      </Button>
      <span className="min-h-4.5 text-caption text-ink-subtle tabular">
        {gpu && `On ${gpuName(gpu.model)}, ${formatMoney(gpu.pricePerHour, gpu.currency)} an hour`}
      </span>
      {request.isError && (
        <span role="alert" className="max-w-xs text-caption text-danger">
          {problemMessage(request.error)}
        </span>
      )}
    </span>
  );
}
