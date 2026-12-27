import { Link } from "wouter";
import type { components } from "@/api/schema.gen";
import { PageTitle } from "@/components/ui/Headers";
import { buttonClasses } from "@/components/ui/Button";
import { Tile, TileLabel, TileLink, type TileTone } from "@/components/ui/Tile";
import { serviceHref, sentence } from "@/lib/catalog";
import { SERVICE_ICONS } from "@/lib/service-icons";

type Service = components["schemas"]["ServiceResponse"];

/** The card each service has, by its place in the catalog: the first goes up a step of the ladder, the rest are plain. */
export function serviceTone(index: number): TileTone {
  return index === 0 ? "raised" : "panel";
}

/**
 * The first service, as the tall tile: its icon, its name and what you bring. It opens the GPUs that can run it. The catalog
 * decides which service is first, so a different one is a change there.
 */
export function MainServiceTile({ service }: { service: Service }) {
  const Icon = SERVICE_ICONS[service.icon];
  return (
    <TileLink href={serviceHref(service.id)} tone={serviceTone(0)} className="row-span-2">
      <Icon aria-hidden="true" className="size-7.5" strokeWidth={1.6} />
      <span className="flex flex-col gap-1">
        <span className="text-section break-words">{service.name}</span>
        <TileLabel>{sentence(service.tagline)}</TileLabel>
      </span>
    </TileLink>
  );
}

/** Any other service: a wide tile, its name and what you bring, its icon at the end. */
export function WideServiceTile({ service, index = 1 }: { service: Service; index?: number }) {
  const Icon = SERVICE_ICONS[service.icon];
  const tone = serviceTone(index);
  return (
    <TileLink
      href={serviceHref(service.id)}
      tone={tone}
      className="col-span-2 flex-row items-center justify-between gap-2"
    >
      <span className="flex min-w-0 flex-col gap-1">
        <span className="text-section break-words">{service.name}</span>
        <TileLabel>{sentence(service.tagline)}</TileLabel>
      </span>
      <Icon aria-hidden="true" className="size-7.5 shrink-0" strokeWidth={1.6} />
    </TileLink>
  );
}

/**
 * With nothing running, the first tile is the question itself, with the services inside it (the first as the volt
 * button, the others as ghost ones), so there is one way to start and no tile twice.
 */
export function QuestionTile({ services, newcomer = false }: { services: Service[]; newcomer?: boolean }) {
  return (
    <Tile
      tone="raised"
      aria-labelledby="question"
      className={services.length > 2 ? "col-span-2 row-span-3" : "col-span-2 row-span-2"}
    >
      {/* A newcomer's page is the welcome, so the question is a section of it, and the screen's one primary is the
          first step above: the services are all secondary here. */}
      {newcomer ? (
        <h2 id="question" className="text-section">
          What do you want to run?
        </h2>
      ) : (
        <PageTitle variant="card" id="question">
          What do you want to run?
        </PageTitle>
      )}
      <div className="mt-4 flex flex-col gap-2">
        {services.map((service, index) => {
          const Icon = SERVICE_ICONS[service.icon];
          return (
            <Link
              key={service.id}
              href={serviceHref(service.id)}
              className={buttonClasses(index === 0 && !newcomer ? "primary" : "secondary", true)}
            >
              <Icon aria-hidden="true" className="size-5" strokeWidth={1.75} />
              {service.name}
            </Link>
          );
        })}
      </div>
    </Tile>
  );
}
