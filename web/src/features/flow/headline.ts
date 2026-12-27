import type { Session } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { serviceOf } from "@/lib/catalog";
import { gpuName, withArticle } from "@/lib/gpu";

type Catalog = components["schemas"]["TemplateList"];

/** Whether its first laptop went away and it's being moved to a similar one. */
export const isMoving = (session: Pick<Session, "state" | "events">): boolean =>
  (session.state === "REQUESTED" || session.state === "MATCHED") &&
  session.events.some((event) => event.state === "HOST_LOST");

/**
 * "Starting on RTX 4060 Laptop": the GPU the renter picked, or the one it's on. A booking that left the choice to us (the
 * command line's, the SDK's) has none until a laptop takes it.
 */
function startingOn(session: Session): string {
  if (isMoving(session)) {
    return "Looking for a similar GPU";
  }
  const gpu = session.state === "PROVISIONING" ? (session.gpu ?? session.picked) : session.picked;
  return gpu ? `Starting on ${gpuName(gpu.model)}` : "Finding a free GPU";
}

/**
 * What a live session is doing, in a few words: "Fine-tuning", "Starting on RTX 4060 Laptop". Home's running bar and the
 * session screen's state both say it this way.
 */
export function headline(session: Session, catalog: Catalog): string {
  switch (session.state) {
    case "REQUESTED":
    case "MATCHED":
    case "PROVISIONING":
      return startingOn(session);
    case "HOST_LOST":
      return "Moving to another GPU";
    case "FINISHING":
      return "Saving your outputs";
    default:
      return serviceOf(catalog, session.templateId)?.runningLabel ?? "Running";
  }
}

/**
 * The live session's title (docs/design/redesign/live-laptop.html): "Fine-tuning on an RTX 4080 Laptop" while it
 * runs; before and after that, what it's doing.
 */
export function sessionTitle(session: Session, catalog: Catalog): string {
  const doing = headline(session, catalog);
  return session.state === "RUNNING" && session.gpu
    ? `${doing} on ${withArticle(gpuName(session.gpu.model))}`
    : doing;
}
