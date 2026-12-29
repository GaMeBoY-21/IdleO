import type { ReactNode } from "react";
import type { Template } from "@/api/queries";
import { KeyValueList } from "@/components/ui/KeyValues";
import { Tile } from "@/components/ui/Tile";
import { aboutRuntime } from "@/lib/catalog";
import type { BookValues, Uploads } from "./form";
import { chosenOption, stepsOf } from "./steps";

/** A file's name among a row's words is marked as one: it's what's downloaded, not a word to translate. */
const withFileNames = (value: string): ReactNode =>
  value.split(/([\w-]+\.[a-z]{2,}\b)/).map((part, index) =>
    index % 2 === 0 ? (
      part
    ) : (
      <span key={part} translate="no">
        {part}
      </span>
    ),
  );

/** A step's label as a summary row's: "How thorough?" reads "How thorough". */
const rowLabel = (label: string) => label.replace(/\?$/, "");

/**
 * The answers so far in a few rows: each input as it's
 * given, each answer, and what comes back. Built from the same steps as the questions, so it never says anything
 * they don't.
 */
export function summaryRows(template: Template, values: BookValues, uploads: Uploads): [string, string][] {
  const rows: [string, string][] = [];
  for (const step of stepsOf(template)) {
    if (step.kind === "input") {
      const { name, required } = step.input;
      const choice = values.inputs[name];
      const upload = uploads[name];
      const given =
        choice?.how === "link"
          ? choice.url.trim() === ""
            ? null
            : "From your link"
          : upload && upload.progress.phase !== "failed"
            ? `${upload.name}${upload.folder ? "/" : ""}`
            : null;
      rows.push([rowLabel(step.input.label), given ?? (required ? "Not chosen yet" : "None")]);
    } else if (step.kind === "preset") {
      const option = chosenOption(template, step.name, values.presets[step.name]);
      const about = option?.minutes == null ? null : aboutRuntime(option.minutes * 60);
      rows.push([
        rowLabel(step.label),
        option ? [option.label, about].filter(Boolean).join(" · ") : "Not chosen",
      ]);
    } else if (step.kind === "param") {
      const value = values.params[step.param.name];
      const text = typeof value === "boolean" ? (value ? "Yes" : "No") : (value ?? "").trim();
      rows.push([rowLabel(step.label), text === "" ? "Not given yet" : text]);
    } else {
      rows.push(["Image", values.imageId === "" ? "Not chosen yet" : "Your checked image"]);
    }
  }
  if (template.youGet) {
    rows.push(["You get", template.youGet]);
  }
  return rows;
}

/**
 * The card that's always in view: on a laptop, in the right column, the GPU, the answers so far, then Rent and what's held;
 * on a phone, held at the foot of the screen, 14 px from its edges, without the answers, which are just above.
 */
export function Summary({
  template,
  values,
  uploads,
  gpu,
  button,
  laptop,
}: {
  template: Template;
  values: BookValues;
  uploads: Uploads;
  gpu: ReactNode;
  button: ReactNode;
  laptop: boolean;
}) {
  if (!laptop) {
    return (
      <Tile
        tone="raised"
        aria-label="Your GPU"
        data-testid="your-request"
        className="sticky bottom-3.5 z-raised mt-auto flex flex-col gap-2"
      >
        {gpu}
        {button}
      </Tile>
    );
  }
  return (
    <Tile as="div" className="flex flex-col gap-4" data-testid="your-request">
      {gpu}
      <div className="border-t border-hairline pt-4">
        <KeyValueList
          layout="split"
          items={summaryRows(template, values, uploads).map(([label, value]) => [
            label,
            withFileNames(value),
          ])}
        />
      </div>
      {button}
    </Tile>
  );
}
