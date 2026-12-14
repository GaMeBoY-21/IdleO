import type { components } from "@/api/schema.gen";
import { aboutRuntime } from "@/lib/catalog";
import { cn } from "@/lib/cn";
import { gigabytes } from "@/lib/gpu";

type Template = components["schemas"]["TemplateResponse"];

/** A template in a few words: "At least 8 GB · about 45 min". */
const facts = (template: Template) =>
  [
    template.ownImage ? "Your own container image, checked first" : null,
    `At least ${gigabytes(template.minVramMb)}`,
    aboutRuntime(template.typicalRuntimeSeconds),
  ]
    .filter(Boolean)
    .join(" · ");

/** Inside a service with more than one template, which one: a short list, the chosen one volt. */
export function TemplateChoice({
  templates,
  selected,
  onPick,
}: {
  templates: Template[];
  selected: string;
  onPick: (templateId: string) => void;
}) {
  return (
    <div role="group" aria-labelledby="template-title" className="flex flex-col gap-2">
      <p id="template-title" className="text-small font-medium text-ink-subtle">
        Which one
      </p>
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
              "flex flex-col gap-1 rounded-card px-4 py-4 text-start transition-colors",
              chosen
                ? "border border-ink-tertiary bg-surface-3 text-ink"
                : "border border-hairline bg-surface-1 hover:bg-surface-2",
            )}
          >
            <span className="text-body font-semibold break-words">{template.name}</span>
            <span className={cn("text-small", chosen ? "text-ink" : "text-ink-subtle")}>
              {facts(template)}
            </span>
          </button>
        );
      })}
    </div>
  );
}
