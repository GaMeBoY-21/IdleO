import type { components } from "@/api/schema.gen";
import { ChevronRight } from "lucide-react";
import { AppLink } from "@/components/ui/AppLink";
import { bookHref, sentence, serviceSentence, serviceTime, serviceTypicalCost } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { SERVICE_ICONS } from "@/lib/service-icons";

type Service = components["schemas"]["ServiceResponse"];
type Catalog = components["schemas"]["TemplateList"];

/**
 * The services, a row each in one frame: its icon, its name, what you bring, and its typical time and cost as quiet meta,
 * never louder than the name. The catalog decides what is here and in which order.
 * Dropping a folder anywhere on Home opens the matching service with it (HomeDrop); while one is over the page the
 * row is ringed in the focus colour.
 */
export function ServicesTile({
  services,
  catalog,
  dropping,
  prices,
  apart = false,
}: {
  services: Service[];
  catalog: Catalog;
  dropping: boolean;
  /** The typical price of each GPU size (`GET /v1/public/availability`), once it has arrived. */
  prices?: Parameters<typeof serviceTypicalCost>[2];
  /** On Book, where choosing one is all there is to do: side by side on a laptop, each with room of its own. */
  apart?: boolean;
}) {
  return (
    <div
      aria-label="Services"
      role="region"
      className={cn(
        "flex flex-col divide-y divide-hairline overflow-hidden rounded-card border border-hairline bg-surface-1",
        apart && "services-apart",
        dropping && "ring-4 ring-focus ring-offset-4 ring-offset-canvas",
      )}
    >
      {services.map((service) => {
        const Icon = SERVICE_ICONS[service.icon];
        const cost = prices ? serviceTypicalCost(catalog, service.id, prices) : null;
        return (
          <AppLink
            key={service.id}
            href={bookHref(service.id)}
            className="tile-motion flex flex-1 items-center gap-4 px-4 py-2"
          >
            <Icon aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
            <span className="flex min-w-0 flex-1 flex-col">
              <span className="text-body font-medium break-words text-ink">{service.name}</span>
              <span className="text-small text-ink-subtle">{serviceSentence(catalog, service.id)}</span>
              {/* Its line is kept from the start, so the cost arriving moves nothing. */}
              <span className="min-h-5 text-small text-ink-subtle tabular">
                {sentence(serviceTime(catalog, service.id))}
                {cost && " · "}
                {cost}
              </span>
            </span>
            <ChevronRight
              aria-hidden="true"
              className="size-4 shrink-0 text-ink-subtle rtl:-scale-x-100"
              strokeWidth={1.75}
            />
          </AppLink>
        );
      })}
    </div>
  );
}
