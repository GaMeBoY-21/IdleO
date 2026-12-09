import type { components } from "@/api/schema.gen";
import { TileLink } from "@/components/ui/Tile";
import { bookHref, sentence, serviceSentence, serviceTime, serviceTypicalCost } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { SERVICE_ICONS } from "@/lib/service-icons";

type Service = components["schemas"]["ServiceResponse"];
type Catalog = components["schemas"]["TemplateList"];

/**
 * The services, one card each (web/DESIGN.md "Type"): its icon, its name, what you bring in ink-muted, and last its
 * typical time and cost as quiet meta, never louder than the name. The catalog decides what is here and in which order.
 * Dropping a folder anywhere on Home opens the matching service with it (HomeDrop); while one is over the page the
 * row is ringed in the focus colour.
 */
export function ServicesTile({
  services,
  catalog,
  dropping,
  prices,
}: {
  services: Service[];
  catalog: Catalog;
  dropping: boolean;
  /** The typical price of each GPU size (`GET /v1/public/availability`), once it has arrived. */
  prices?: Parameters<typeof serviceTypicalCost>[2];
}) {
  return (
    <div
      aria-label="Services"
      role="region"
      className={cn(
        "grid cols-cards gap-4 rounded-card",
        dropping && "ring-4 ring-focus ring-offset-4 ring-offset-canvas",
      )}
    >
      {services.map((service) => {
        const Icon = SERVICE_ICONS[service.icon];
        const cost = prices ? serviceTypicalCost(catalog, service.id, prices) : null;
        return (
          <TileLink key={service.id} href={bookHref(service.id)} size="lg" className="justify-start gap-4">
            <span
              aria-hidden="true"
              className="flex size-8 items-center justify-center rounded-control border border-hairline bg-surface-2 text-ink"
            >
              <Icon className="size-4" strokeWidth={1.75} />
            </span>
            <span className="flex flex-col gap-1">
              <span className="text-card font-semibold break-words text-ink">{service.name}</span>
              <span className="text-small text-ink-muted">{serviceSentence(catalog, service.id)}</span>
            </span>
            {/* Its line is kept from the start, so the cost arriving moves nothing. */}
            <span className="mt-auto min-h-5 text-small text-ink-subtle tabular">
              {sentence(serviceTime(catalog, service.id))}
              {cost && " · "}
              {cost}
            </span>
          </TileLink>
        );
      })}
    </div>
  );
}
