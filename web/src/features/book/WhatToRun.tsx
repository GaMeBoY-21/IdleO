import type { components } from "@/api/schema.gen";
import { aboutRuntime } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { gigabytes } from "@/lib/gpu";
import { say } from "virtual:words";

type Template = components["schemas"]["TemplateResponse"];

/** A template in a few words: "At least 8 GB · about 45 min". */
const facts = (template: Template) =>
  [
    `At least ${gigabytes(template.minVramMb)}`,
    template.ownImage ? say("checked before it runs") : null,
    aboutRuntime(template.typicalRuntimeSeconds),
  ]
    .filter(Boolean)
    .join(" · ");

/** What to run, of what the picked GPU can: a short list, the chosen one marked. */
export function TemplateChoice({
  templates,
  selected,
  onPick,
}: {
  templates: Template[];
  /** None while nothing is chosen yet. */
  selected: string | null;
  onPick: (templateId: string) => void;
}) {
  return (
    <div role="group" aria-label="What to run" className="flex flex-col gap-2 p-4">
      <div className="grid grid-cols-1 gap-2 md:grid-cols-2">
        {templates.map((template) => {
          const chosen = template.id === selected;
          return (
            <button
              key={template.id}
              type="button"
              aria-pressed={chosen}
              value={template.id}
              onClick={() => onPick(template.id)}
              className={cn(
                "flex flex-col gap-1 rounded-control px-4 py-2 text-start transition-colors",
                chosen
                  ? "border border-ink-tertiary bg-surface-3 text-ink"
                  : "border border-hairline bg-surface-1 hover:bg-surface-2",
              )}
            >
              <span className="text-body font-medium break-words">{template.name}</span>
              <span className={cn("text-small", chosen ? "text-ink" : "text-ink-subtle")}>
                {facts(template)}
              </span>
            </button>
          );
        })}
      </div>
    </div>
  );
}
