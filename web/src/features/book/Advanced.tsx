import { ChevronDown } from "lucide-react";
import { useFormContext, useFormState } from "react-hook-form";
import type { Template } from "@/api/queries";
import { Field } from "@/components/ui/Field";
import { Select, TextArea } from "@/components/ui/Inputs";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { countryName } from "@/lib/countries";
import { currencySign, moneyStep } from "@/lib/money";
import { region } from "@/lib/region";
import { hoursAndMinutes, type BookValues } from "./form";
import { ParamFields } from "./ParamFields";
import { advancedParams, asksGpuMemory } from "./steps";
import { classGigabytes, classMb, GPU_CLASSES_GB } from "./vram";

/** The Advanced row's line: what's in it, "Learning rate, LoRA rank, time limit, the most per hour · defaults set". */
export function advancedSummary(template: Template): string {
  const names = [
    ...advancedParams(template).map((param) => param.label),
    ...(asksGpuMemory(template) ? [] : ["GPU memory"]),
    "time limit",
    "the most per hour",
    "where it can run",
    "what it can reach",
  ];
  // "Learning rate" reads "learning rate" mid-line; "LoRA rank" stays as it is.
  const inLine = (name: string) =>
    /^[A-Z][a-z]*(\s|$)/.test(name) ? name.charAt(0).toLowerCase() + name.slice(1) : name;
  const line = names
    .map((name, i) => (i === 0 ? name.charAt(0).toUpperCase() + name.slice(1) : inLine(name)))
    .join(", ");
  return `${line} · sensible defaults set`;
}

/**
 * What the job reaches (ADR 0081): the package and model sites (PyPI, Hugging Face, GitHub, PyTorch, NVIDIA, conda), or
 * only its links' sites; and, with none, what the template's own job then can't download.
 */
function internetHint(template: Template, internet: BookValues["internet"]): string {
  if (internet === "packages") {
    return "PyPI, Hugging Face, GitHub, PyTorch, NVIDIA and conda, and your links' sites. Nothing else.";
  }
  const needs = template.internetNeeds;
  return needs.length > 0
    ? `Only your links' sites. This job downloads from ${needs.join(" and ")}, so it can't without them.`
    : "Only your links' sites.";
}

/**
 * "Advanced" (docs/design/redesign/book-finetune-laptop.html): one collapsed row, opened in place, holding every
 * advanced parameter with its default, GPU memory beyond what the job needs (unless it's asked as a question), the
 * most per hour (empty: we pick) and the time limit. It opens by itself when something in it needs fixing.
 */
export function Advanced({
  template,
  neededMb,
  open,
  onToggle,
}: {
  template: Template;
  neededMb: number;
  open: boolean;
  onToggle: () => void;
}) {
  const form = useFormContext<BookValues>();
  const { errors } = useFormState({ control: form.control });
  const runtimeError = errors.runtimeHours?.message ?? errors.runtimeMinutes?.message;
  const more = GPU_CLASSES_GB.map(classMb).filter((mb) => mb > neededMb);
  const internet = form.watch("internet");

  return (
    <Tile as="section" className="flex flex-col gap-4">
      <button
        type="button"
        aria-expanded={open}
        aria-controls="advanced"
        onClick={onToggle}
        className="flex w-full items-center gap-4 rounded-control text-start"
      >
        <span className="flex min-w-0 flex-1 flex-col gap-1">
          <span className="text-body font-medium">Advanced</span>
          <span className="text-small text-ink-subtle">{advancedSummary(template)}</span>
        </span>
        <ChevronDown
          aria-hidden="true"
          className={cn("size-5 shrink-0 transition-transform", open && "rotate-180")}
          strokeWidth={2}
        />
      </button>
      {/* Its fields are drawn only once it's opened: the screen's first paint doesn't wait on them, and their
          values are kept in the form meanwhile. */}
      <div id="advanced" hidden={!open} className={open ? "fields" : undefined}>
        {open && (
          <>
            {advancedParams(template).length > 0 && <ParamFields params={advancedParams(template)} />}
            {!asksGpuMemory(template) && (
              <Select
                label="GPU memory"
                hint="More than the job needs only narrows the GPUs that fit."
                error={errors.vramMb?.message}
                {...form.register("vramMb")}
              >
                <option value="">What it needs: {classGigabytes(neededMb)}</option>
                {more.map((mb) => (
                  <option key={mb} value={String(mb)}>
                    At least {classGigabytes(mb)}
                  </option>
                ))}
              </Select>
            )}
            <Field
              label={`The most per hour, in ${currencySign()} (optional)`}
              type="number"
              inputMode="decimal"
              step={moneyStep()}
              min={moneyStep()}
              placeholder="We pick"
              hint="Empty: the best free GPU. Set: only GPUs at this price or less."
              error={errors.maxPerHour?.message}
              {...form.register("maxPerHour")}
            />
            <Select
              label="Where it can run"
              hint="Your files go to the laptop it runs on. Fewer GPUs fit when you narrow it."
              {...form.register("hostsIn")}
            >
              <option value="anywhere">Anywhere</option>
              <option value="my-country">Only hosts in {countryName(region().country)}</option>
              <option value="eu">Only hosts in the EU</option>
            </Select>
            <Select
              label="What it can reach on the internet"
              hint={internetHint(template, internet)}
              {...form.register("internet")}
            >
              <option value="packages">Package and model sites</option>
              <option value="none">No internet</option>
            </Select>
            {internet === "packages" && (
              <TextArea
                label="More sites (optional)"
                hint="One a line, up to 10: example.org, or *.example.org for its sites one level down."
                rows={2}
                spellCheck={false}
                autoCapitalize="none"
                error={errors.sites?.message}
                {...form.register("sites")}
              />
            )}
            <fieldset className="flex flex-col gap-2">
              <legend className="mb-2 text-small font-medium">Time limit</legend>
              <div className="grid grid-cols-2 gap-2">
                {(["runtimeHours", "runtimeMinutes"] as const).map((name) => (
                  <Field
                    key={name}
                    label={name === "runtimeHours" ? "Hours" : "Minutes"}
                    type="number"
                    inputMode="numeric"
                    min="0"
                    max={name === "runtimeMinutes" ? "59" : undefined}
                    step="1"
                    aria-invalid={errors[name] ? true : undefined}
                    {...form.register(name)}
                  />
                ))}
              </div>
              <p className={cn("text-caption", runtimeError ? "text-danger" : "text-ink-subtle")}>
                {runtimeError ??
                  `It stops after this long, up to ${hoursAndMinutes(template.maxRuntimeCapSeconds)}.`}
              </p>
            </fieldset>
          </>
        )}
      </div>
    </Tile>
  );
}
