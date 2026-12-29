import { say } from "virtual:words";
import type { Gpu } from "@/api/gpus";
import { countryName } from "@/lib/countries";
import { formatCount } from "@/lib/region";
import { gigabytes } from "@/lib/gpu";
import { formatMoney } from "@/lib/money";

/**
 * Every figure of a GPU, said one way on its card, in the table, side by side and on its own page (ADR 0087). A figure nobody
 * has is null and said to be so ("Not measured" by us, "Not reported" by its app), never guessed.
 */
export const speed = (gpu: Gpu) => (gpu.speed == null ? null : formatCount(gpu.speed));

/** "94 Mbps", "3.5 Mbps". */
export const megabits = (kbps: number | null | undefined) =>
  kbps == null ? null : `${kbps >= 10_000 ? Math.round(kbps / 1000) : Math.round(kbps / 100) / 10} Mbps`;

const RELIABILITY: Record<Gpu["reliability"], string> = {
  good: "Good",
  fair: "Fair",
  // Too few sessions to say either way, which is no mark against it.
  new: "New here",
};
export const reliability = (gpu: Gpu) => RELIABILITY[gpu.reliability];

/** "4.6 of 5 (10+)": only once five renters have rated it. */
export const rating = (gpu: Gpu) =>
  gpu.rating == null || gpu.ratings == null ? null : `${gpu.rating.toFixed(1)} of 5 (${gpu.ratings}+)`;

const STATE: Record<Gpu["state"], string> = {
  free: "Free now",
  "in-use": "In use",
  paused: "Paused",
};
export const stateWords = (gpu: Gpu) => STATE[gpu.state];

export const NOT_MEASURED = "Not measured";
export const NOT_REPORTED = "Not reported";

export interface Figure {
  id: string;
  label: string;
  value: (gpu: Gpu) => string | null;
  /** What it says with no value. */
  missing: string;
  /** Higher is better; null for a GPU nobody can judge by it. Left out where nothing is better than another. */
  score?: (gpu: Gpu) => number | null;
}

/** In the order they matter to someone choosing. */
export const FIGURES: Figure[] = [
  {
    id: "price",
    label: "Price an hour",
    value: (gpu) => formatMoney(gpu.pricePerHour, gpu.currency),
    missing: "",
    score: (gpu) => -gpu.pricePerHour,
  },
  {
    id: "gpu-memory",
    label: "GPU memory",
    value: (gpu) => gigabytes(gpu.gpuMemoryMb),
    missing: "",
    score: (gpu) => Math.round(gpu.gpuMemoryMb / 1024),
  },
  { id: "speed", label: "Speed", value: speed, missing: NOT_MEASURED, score: (gpu) => gpu.speed ?? null },
  {
    id: "reliability",
    label: "Reliability",
    value: reliability,
    missing: "",
    score: (gpu) => ({ good: 2, fair: 1, new: null })[gpu.reliability],
  },
  {
    id: "rating",
    label: "Renters' rating",
    value: rating,
    missing: "Too few ratings yet",
    score: (gpu) => gpu.rating ?? null,
  },
  {
    id: "download",
    label: "Download",
    value: (gpu) => megabits(gpu.downloadKbps),
    missing: NOT_MEASURED,
    score: (gpu) => gpu.downloadKbps ?? null,
  },
  {
    id: "upload",
    label: "Upload",
    value: (gpu) => megabits(gpu.uploadKbps),
    missing: NOT_MEASURED,
    score: (gpu) => gpu.uploadKbps ?? null,
  },
  { id: "cpu", label: "Processor", value: (gpu) => gpu.cpu ?? null, missing: NOT_REPORTED },
  {
    id: "cores",
    label: "Processor cores",
    value: (gpu) => (gpu.cpuCores == null ? null : String(gpu.cpuCores)),
    missing: NOT_REPORTED,
    score: (gpu) => gpu.cpuCores ?? null,
  },
  {
    id: "memory",
    label: "Memory (RAM)",
    value: (gpu) => (gpu.memoryMb == null ? null : gigabytes(gpu.memoryMb)),
    missing: NOT_REPORTED,
    score: (gpu) => (gpu.memoryMb == null ? null : Math.round(gpu.memoryMb / 1024)),
  },
  {
    id: "job-memory",
    label: "Memory for your job",
    value: (gpu) => (gpu.jobMemoryMb == null ? null : gigabytes(gpu.jobMemoryMb)),
    missing: NOT_REPORTED,
    score: (gpu) => (gpu.jobMemoryMb == null ? null : Math.round(gpu.jobMemoryMb / 1024)),
  },
  {
    id: "disk",
    label: "Free disk",
    value: (gpu) => (gpu.freeDiskMb == null ? null : gigabytes(gpu.freeDiskMb)),
    missing: NOT_REPORTED,
    score: (gpu) => (gpu.freeDiskMb == null ? null : Math.round(gpu.freeDiskMb / 1024)),
  },
  { id: "cuda", label: "CUDA", value: (gpu) => gpu.cuda ?? null, missing: NOT_REPORTED },
  {
    id: "country",
    label: "Country",
    value: (gpu) => (gpu.country == null ? null : countryName(gpu.country)),
    // Fewer than three laptops in one country, and none of them says so: one alone could be a person.
    missing: "Not shown: few GPUs there",
  },
];

/**
 * The GPUs with the best of a figure, by id, to mark in a comparison: only when at least two have it and they differ. A GPU
 * without the figure is left out of the judging, so it never loses by it.
 */
export function best(figure: Figure, gpus: readonly Gpu[]): Set<string> {
  const scored = gpus.flatMap((gpu) => {
    const score = figure.score?.(gpu) ?? null;
    return score === null ? [] : [{ id: gpu.id, score }];
  });
  const top = Math.max(...scored.map(({ score }) => score));
  if (scored.length < 2 || scored.every(({ score }) => score === top)) {
    return new Set();
  }
  return new Set(scored.filter(({ score }) => score === top).map(({ id }) => id));
}

/** A card's one quiet line: how fast, how reliable, how quick its internet; what's missing says so. */
export const cardLine = (gpu: Gpu): string =>
  [
    gpu.speed == null ? say("Speed not measured") : `Speed ${speed(gpu)}`,
    gpu.reliability === "new"
      ? say("New here")
      : gpu.reliability === "good"
        ? say("Good reliability")
        : say("Fair reliability"),
    gpu.downloadKbps == null ? say("Internet not measured") : `${megabits(gpu.downloadKbps)}`,
  ].join(" · ");
