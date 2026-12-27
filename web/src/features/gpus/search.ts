import { mbPerGb } from "../../../../api/gpu-classes.json";
import type { GpuQuery } from "@/api/gpus";
import { parseMoney } from "@/lib/money";

/**
 * What the GPUs page shows, kept in its address: back, forward, reload and a link all keep it. The names are short, since
 * people see them.
 */
export const SORTS = {
  best: "Best overall",
  price: "Cheapest first",
  fastest: "Fastest first",
  value: "Most speed for the price",
  memory: "Most GPU memory",
  reliable: "Most reliable",
} as const;
export type Sort = keyof typeof SORTS;

/** Behind "More filters". */
export const MORE = ["reliability", "net", "cores", "ram", "disk", "country", "cuda"] as const;
/** Every filter an address can carry, `free` apart: it's always on the page. */
export const FILTERS = ["model", "memory", "max", ...MORE] as const;
export type Filter = (typeof FILTERS)[number];

/** With this few laptops online, only sorting and "Free now" are worth their room. */
export const FEW = 8;
export const PAGE = 60;
/** The most GPUs side by side. */
export const MOST_COMPARED = 3;

const whole = (search: URLSearchParams, name: string): number | undefined => {
  const value = Number(search.get(name));
  return Number.isSafeInteger(value) && value > 0 ? value : undefined;
};

export const sortOf = (search: URLSearchParams): Sort => {
  const sort = search.get("sort");
  return sort !== null && sort in SORTS ? (sort as Sort) : "best";
};

export const viewOf = (search: URLSearchParams): "cards" | "table" | "compare" => {
  const view = search.get("view");
  return view === "table" || view === "compare" ? view : "cards";
};

export const comparedIn = (search: URLSearchParams): string[] =>
  (search.get("compare") ?? "").split(",").filter(Boolean).slice(0, MOST_COMPARED);

/** The address's filters as the API takes them; one that isn't a whole number is as if it weren't there. */
export function queryOf(search: URLSearchParams, templateId: string | undefined): GpuQuery {
  const memory = whole(search, "memory");
  const max = parseMoney(search.get("max") ?? "");
  const net = whole(search, "net");
  const ram = whole(search, "ram");
  const disk = whole(search, "disk");
  const cuda = search.get("cuda");
  const country = search.get("country");
  const model = search.get("model");
  const at = whole(search, "at");
  const cores = whole(search, "cores");
  return {
    sort: sortOf(search),
    limit: PAGE,
    ...(at ? { offset: at } : {}),
    ...(search.get("free") === "1" ? { free: true } : {}),
    ...(model ? { model } : {}),
    ...(memory ? { minGpuMemoryMb: memory * mbPerGb } : {}),
    ...(max !== null && max > 0 ? { maxPricePerHour: max } : {}),
    ...(search.get("reliability") === "good" ? { reliability: "good" } : {}),
    ...(net ? { minDownloadKbps: net * 1000 } : {}),
    ...(cores ? { minCpuCores: cores } : {}),
    ...(ram ? { minMemoryMb: ram * mbPerGb } : {}),
    ...(disk ? { minFreeDiskMb: disk * mbPerGb } : {}),
    ...(country ? { country } : {}),
    ...(cuda && /^\d{1,2}(\.\d{1,2})?$/.test(cuda) ? { minCuda: cuda } : {}),
    ...(templateId ? { templateId } : {}),
  };
}

/** The address with these changed: null takes one out. A list ordered or narrowed another way starts at its beginning. */
export function changed(search: URLSearchParams, change: Record<string, string | null>): string {
  const next = new URLSearchParams(search);
  if (!("compare" in change || "view" in change)) {
    next.delete("at");
  }
  for (const [name, value] of Object.entries(change)) {
    if (value === null || value === "") {
      next.delete(name);
    } else {
      next.set(name, value);
    }
  }
  const text = next.toString();
  return `/browse/${text ? `?${text}` : ""}`;
}
