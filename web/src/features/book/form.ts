import * as z from "zod/mini";
import type { components } from "@/api/schema.gen";
import type { Session, Template } from "@/api/queries";
import { parseMoney, moneyInput } from "@/lib/money";
import { paramDefaults, paramsSchema, paramValuesFrom, toParams, type ParamFormValues } from "./params";
import { budgetOf, presetDefaults, presetSets } from "./steps";
import type { InputUpload } from "@/features/upload/useUploads";
import { neededMb } from "./vram";

export type CreateSession = components["schemas"]["CreateSessionRequest"];

/** How an input is given: uploaded now, picked from My files (both an upload), or a link the job fetches. */
export type InputHow = "upload" | "files" | "link";
export interface InputChoice {
  how: InputHow;
  url: string;
}

/** The booking form, as it's edited: text where the renter types, so nothing they type is lost or rounded. */
export interface BookValues {
  inputs: Record<string, InputChoice>;
  /** Each preset question's chosen option. */
  presets: Record<string, string>;
  params: ParamFormValues;
  /**
   * If the laptop goes away (ADR 0087, ADR 0095): carry on from the last checkpoint on a similar GPU at the same price or
   * less; the same, and start again if there's none; or never run it again.
   */
  ifLost: "carry" | "again" | "never";
  /** Advanced: where its host may be, and so where the renter's data goes (ADR 0066). */
  hostsIn: "anywhere" | "my-country" | "eu";
  /** Advanced: what the job reaches on the internet (ADR 0081): the package and model sites, or only its links' sites. */
  internet: "packages" | "none";
  /** Advanced: more sites it may reach, as typed, one a line; the server checks each. */
  sites: string;
  /** Advanced: the saved secrets its job gets, by name only. */
  secrets: SecretChoice[];
  /** The budget, the spending cap, in the account's currency: a chip's amount, or what's typed under "Other amount". */
  budget: string;
  otherBudget: boolean;
  runtimeHours: string;
  runtimeMinutes: string;
  /** The renter's own checked image, for the template that runs one (ADR 0042); "" until one is chosen. */
  imageId: string;
}

/** A saved secret the job gets, by name (ADR 0088): a file always, and a variable when asked. */
export interface SecretChoice {
  name: string;
  variable: boolean;
}

/** The most secrets one job gets (the server's JobSecrets.MOST_FOR_A_JOB). */
export const MOST_SECRETS = 10;

/** Each input's upload, by name; null where nothing is chosen. */
export type Uploads = Record<string, InputUpload | null>;

const runtimeParts = (seconds: number) => ({
  runtimeHours: String(Math.floor(seconds / 3600)),
  runtimeMinutes: String(Math.floor((seconds % 3600) / 60)),
});

const firstHow = (input: Template["inputs"][number]): InputHow => (input.upload ? "upload" : "link");

export function defaultValues(template: Template): BookValues {
  const presets = presetDefaults(template);
  return {
    inputs: Object.fromEntries(
      template.inputs.map((input) => [input.name, { how: firstHow(input), url: "" }]),
    ),
    presets,
    params: { ...paramDefaults(template.params), ...asFormValues(presetSets(template, presets)) },
    ifLost: "carry",
    hostsIn: "anywhere",
    internet: "packages",
    sites: "",
    secrets: [],
    budget: moneyInput(budgetOf(template).initial),
    otherBudget: false,
    ...runtimeParts(template.defaultMaxRuntimeSeconds),
    imageId: "",
  };
}

const asFormValues = (values: Record<string, string | number | boolean>): ParamFormValues =>
  Object.fromEntries(
    Object.entries(values).map(([name, value]) => [name, typeof value === "boolean" ? value : String(value)]),
  );

/**
 * Run again: the form filled from an earlier session of the same template, its answers, presets and inputs. Its GPU and
 * price are the ones just picked, never the earlier session's. Its uploads come back through Prepared.tsx.
 */
export function valuesFrom(template: Template, session: Session): BookValues {
  const values = defaultValues(template);
  const chips = budgetOf(template).chips;
  return {
    ...values,
    inputs: Object.fromEntries(
      template.inputs.map((input) => {
        const given = session.inputs[input.name];
        return [
          input.name,
          given?.url
            ? { how: "link", url: given.url }
            : { how: given?.uploadId ? "files" : firstHow(input), url: "" },
        ];
      }),
    ),
    presets: { ...values.presets, ...session.presets },
    params: paramValuesFrom(template.params, session.params),
    ifLost: session.ifLost === "stop" ? "never" : session.jobKind === "restartable" ? "again" : "carry",
    hostsIn: session.hostsIn,
    internet: session.internet.mode === "none" ? "none" : "packages",
    sites: (session.internet.sites ?? []).join("\n"),
    secrets: session.secrets.map(({ name, variable }) => ({ name, variable: variable === true })),
    budget: moneyInput(session.maxSpendPaise),
    otherBudget: !chips.includes(session.maxSpendPaise),
    ...runtimeParts(Math.min(session.maxRuntimeSeconds, template.maxRuntimeCapSeconds)),
    // Run again runs the same image as checked; the booking says so if it can't any more.
    imageId: session.imageId ?? "",
  };
}

const runtimeSeconds = (values: Pick<BookValues, "runtimeHours" | "runtimeMinutes">) =>
  (Number(values.runtimeHours || "0") * 60 + Number(values.runtimeMinutes || "0")) * 60;

const WHOLE = /^\d{1,3}$/;
/** The most sites a booking adds (the server's InternetSites.MOST_ADDED). */
export const MOST_SITES = 10;
/** The sites typed under Advanced, one a line (commas and spaces split them too). */
export const sitesOf = (typed: string) => typed.split(/[\s,]+/).filter(Boolean);
export const LINK = /^https:\/\/[^\s/]+\.[^\s]*$/i;

/** "2 hours", "1 hour 30 minutes", "45 minutes". */
export function hoursAndMinutes(seconds: number): string {
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  const parts = [
    hours > 0 ? `${hours} hour${hours === 1 ? "" : "s"}` : "",
    minutes > 0 ? `${minutes} minute${minutes === 1 ? "" : "s"}` : "",
  ];
  return parts.filter(Boolean).join(" ") || "0 minutes";
}

/** Every check the form makes before a quote or a request; the server makes them again, and its answer is final. */
export function bookSchema(template: Template) {
  const cap = template.maxRuntimeCapSeconds;
  const input = z.object({ how: z.enum(["upload", "files", "link"]), url: z.string() }).check(
    z.refine((choice) => choice.how !== "link" || choice.url.trim() === "" || LINK.test(choice.url.trim()), {
      message: "Enter a link that starts with https://",
      path: ["url"],
    }),
  );
  return z
    .object({
      inputs: z.record(z.string(), input),
      presets: z.record(z.string(), z.string()),
      params: paramsSchema(template.params),
      ifLost: z.enum(["carry", "again", "never"]),
      hostsIn: z.enum(["anywhere", "my-country", "eu"]),
      internet: z.enum(["packages", "none"]),
      sites: z
        .string()
        .check(z.refine((value) => sitesOf(value).length <= MOST_SITES, `Add at most ${MOST_SITES} sites.`)),
      secrets: z
        .array(z.object({ name: z.string(), variable: z.boolean() }))
        .check(z.maxLength(MOST_SECRETS, `A job gets at most ${MOST_SECRETS} secrets.`)),
      budget: z
        .string()
        .check(z.refine((value) => (parseMoney(value) ?? 0) >= 1, "Enter an amount, like 50 or 12.50.")),
      otherBudget: z.boolean(),
      imageId: z
        .string()
        .check(z.refine((value) => !template.ownImage || value !== "", "Choose one of your checked images.")),
      runtimeHours: z
        .string()
        .check(z.refine((value) => value === "" || WHOLE.test(value), "Enter whole hours.")),
      runtimeMinutes: z
        .string()
        .check(
          z.refine(
            (value) => value === "" || (WHOLE.test(value) && Number(value) < 60),
            "Enter 0 to 59 minutes.",
          ),
        ),
    })
    .check(
      z.refine((values) => runtimeSeconds(values) >= 60 && runtimeSeconds(values) <= cap, {
        message: `Choose between 1 minute and ${hoursAndMinutes(cap)}.`,
        path: ["runtimeHours"],
      }),
    );
}

/** The input sizing GPU memory: its upload's size, or null for a link or nothing yet (the template's minimum). */
export function modelBytes(template: Template, values: BookValues, uploads: Uploads): number | null {
  const name = template.vramFromInput?.input;
  if (!name || values.inputs[name]?.how === "link") {
    return null;
  }
  return uploads[name]?.size ?? null;
}

/** The GPU memory this job needs, from its model as given, which the picked GPU must have. */
export const vramToAsk = (template: Template, values: BookValues, uploads: Uploads): number =>
  neededMb(template, modelBytes(template, values, uploads));

/** Whether an input has what it needs: a link typed, or an upload that hasn't failed. */
export function inputGiven(values: BookValues, uploads: Uploads, name: string): boolean {
  const choice = values.inputs[name];
  if (choice?.how === "link") {
    return choice.url.trim() !== "";
  }
  const upload = uploads[name];
  return upload != null && upload.progress.phase !== "failed" && upload.progress.phase !== "cancelled";
}

/**
 * The upload a booking or quote names for an input: one that's ready, or one still going up in pieces, which can be
 * rented before it ends (ADR 0104). Null while there's none to name.
 */
export function bookableUpload(upload: InputUpload | null | undefined): string | null {
  const progress = upload?.progress;
  return progress && (progress.phase === "ready" || (progress.inPieces && progress.phase === "uploading"))
    ? progress.uploadId
    : null;
}

/**
 * The API's request for these values and uploads: the one GPU picked, at the price the renter saw, exactly, in minor units
 * (ADR 0087); the server refuses it if either has changed. A quote takes the same request with only the inputs that can
 * be named so far, and the GPU memory the uploads still going will need.
 */
export function toRequest(
  template: Template,
  values: BookValues,
  uploads: Uploads,
  gpu: { id: string; pricePerHour: number },
): CreateSession {
  const inputs: NonNullable<CreateSession["inputs"]> = {};
  for (const input of template.inputs) {
    const choice = values.inputs[input.name];
    const uploadId = bookableUpload(uploads[input.name]);
    if (choice?.how === "link") {
      if (choice.url.trim() !== "") {
        inputs[input.name] = { url: choice.url.trim() };
      }
    } else if (uploadId !== null) {
      inputs[input.name] = { uploadId };
    }
  }
  return {
    templateId: template.id,
    params: toParams(template.params, values.params),
    presets: values.presets,
    inputs,
    vramNeededMb: vramToAsk(template, values, uploads),
    gpu: gpu.id,
    gpuPricePerHour: gpu.pricePerHour,
    ifLost: values.ifLost === "never" ? "stop" : "move",
    // Only code we know nothing about is the renter's to say: a service's own job says for itself.
    ...(!template.jobKind && values.ifLost !== "never" ? { restartable: values.ifLost === "again" } : {}),
    ...(values.hostsIn === "anywhere" ? {} : { hostsIn: values.hostsIn }),
    ...internetOf(values),
    ...(values.secrets.length > 0 ? { secrets: values.secrets } : {}),
    maxSpendPaise: parseMoney(values.budget) ?? 1,
    maxRuntimeSeconds: runtimeSeconds(values),
    ...(template.ownImage && values.imageId !== "" ? { imageId: values.imageId } : {}),
  };
}

/** What the job reaches, as the request says it: nothing when it's the default list and no more sites. */
function internetOf(values: Pick<BookValues, "internet" | "sites">): Pick<CreateSession, "internet"> {
  const sites = values.internet === "none" ? [] : sitesOf(values.sites);
  return values.internet === "packages" && sites.length === 0
    ? {}
    : { internet: { mode: values.internet, sites } };
}
