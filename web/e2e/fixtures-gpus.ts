import type { Request } from "@playwright/test";
import type { Gpu, GpuPage } from "../src/api/gpus";
import { templateList } from "./fixtures";

/**
 * The GPUs a renter picks from (`GET /v1/gpus`, ADR 0087), as the API lists them: no host, no name, and a figure nobody
 * measured or reported left out. The fake API narrows and orders them as the server does.
 */
const gpuId = (n: number) => `01a1a000-0000-4000-8000-${String(n).padStart(12, "0")}`;

const runsOn = (gpuMemoryMb: number) =>
  templateList.filter((template) => template.minVramMb <= gpuMemoryMb).map((template) => template.id);

const listing = (n: number, model: string, gpuMemoryMb: number, more: Partial<Gpu>): Gpu => ({
  id: gpuId(n),
  model: `NVIDIA GeForce ${model}`,
  gpuMemoryMb,
  state: "free",
  pricePerHour: 600,
  currency: "INR",
  reliability: "good",
  speed: null,
  speedMeasuredOn: null,
  rating: null,
  ratings: null,
  downloadKbps: null,
  uploadKbps: null,
  cpu: null,
  cpuCores: null,
  memoryMb: null,
  freeDiskMb: null,
  cuda: null,
  country: null,
  runs: runsOn(gpuMemoryMb),
  ...more,
});

export const gpus: Gpu[] = [
  listing(1, "RTX 4080 Laptop GPU", 12_282, {
    pricePerHour: 1_080,
    speed: 121,
    speedMeasuredOn: "2026-10-09",
    rating: 4.8,
    ratings: 10,
    downloadKbps: 94_000,
    uploadKbps: 41_000,
    cpu: "13th Gen Intel(R) Core(TM) i9-13980HX",
    cpuCores: 24,
    memoryMb: 32_480,
    freeDiskMb: 412_000,
    cuda: "12.8",
    country: "IN",
  }),
  listing(2, "RTX 4060 Laptop GPU", 8_188, {
    pricePerHour: 720,
    speed: 72,
    speedMeasuredOn: "2026-10-11",
    downloadKbps: 48_500,
    uploadKbps: 19_800,
    cpu: "AMD Ryzen 7 7840HS",
    cpuCores: 8,
    memoryMb: 16_300,
    freeDiskMb: 180_000,
    cuda: "12.6",
    country: "IN",
  }),
  listing(3, "RTX 3060 Laptop GPU", 6_144, {
    pricePerHour: 480,
    reliability: "fair",
    speed: 48,
    speedMeasuredOn: "2026-09-28",
    downloadKbps: 9_400,
    uploadKbps: 4_100,
    cpu: "AMD Ryzen 7 5800H",
    cpuCores: 8,
    memoryMb: 16_300,
    freeDiskMb: 64_000,
    cuda: "12.2",
    country: "IN",
  }),
  // Here since this morning, on an earlier app: nothing measured yet, and nothing guessed.
  listing(4, "RTX 3050 Laptop GPU", 4_096, { pricePerHour: 360, reliability: "new" }),
  listing(5, "RTX 4070 Laptop GPU", 8_188, {
    pricePerHour: 900,
    state: "in-use",
    speed: 84,
    speedMeasuredOn: "2026-10-02",
    rating: 4.6,
    ratings: 5,
    downloadKbps: 121_000,
    uploadKbps: 88_000,
    cpu: "13th Gen Intel(R) Core(TM) i7-13700HX",
    cpuCores: 16,
    memoryMb: 32_480,
    freeDiskMb: 240_000,
    cuda: "12.8",
    country: "IN",
  }),
  listing(6, "RTX 4090", 24_564, {
    pricePerHour: 1_800,
    state: "in-use",
    speed: 302,
    speedMeasuredOn: "2026-10-12",
    downloadKbps: 210_000,
    uploadKbps: 105_000,
    cpu: "AMD Ryzen 9 7950X",
    cpuCores: 16,
    memoryMb: 65_200,
    freeDiskMb: 900_000,
    cuda: "12.8",
  }),
];
export const RTX_4080 = gpus[0]!;
export const RTX_4060 = gpus[1]!;
export const RTX_3050 = gpus[3]!;

/** Enough of them that filters are worth their room (`many`): each kind several times, at its own price. */
export const manyGpus: Gpu[] = Array.from({ length: 24 }, (_, n) => {
  const like = gpus[n % gpus.length]!;
  return { ...like, id: gpuId(100 + n), pricePerHour: like.pricePerHour + Math.floor(n / gpus.length) * 60 };
});

const ORDER: Record<string, (gpu: Gpu) => number> = {
  price: (gpu) => gpu.pricePerHour,
  fastest: (gpu) => -(gpu.speed ?? 0),
  value: (gpu) => -(gpu.speed ?? 0) / gpu.pricePerHour,
  memory: (gpu) => -gpu.gpuMemoryMb,
  reliable: (gpu) => ({ good: 0, new: 1, fair: 2 })[gpu.reliability],
};

/** `GET /v1/gpus`: what of `all` the query's filters leave, the free ones first. */
export function gpuList(request: Request, all: Gpu[] = gpus): { json: GpuPage } {
  const query = new URL(request.url()).searchParams;
  const least = (name: string) => Number(query.get(name) ?? "0");
  const order = ORDER[query.get("sort") ?? "best"] ?? (() => 0);
  const template = query.get("templateId");
  const fits = all
    .filter(
      (gpu) =>
        (query.get("free") !== "true" || gpu.state === "free") &&
        (!query.get("model") || gpu.model === query.get("model")) &&
        (!template || gpu.runs.includes(template)) &&
        gpu.gpuMemoryMb >= least("minGpuMemoryMb") &&
        (gpu.downloadKbps ?? 0) >= least("minDownloadKbps") &&
        (!query.get("maxPricePerHour") || gpu.pricePerHour <= least("maxPricePerHour")),
    )
    .sort((a, b) => Number(a.state !== "free") - Number(b.state !== "free") || order(a) - order(b));
  const limit = least("limit") || 60;
  return {
    json: {
      gpus: fits.slice(0, limit),
      total: fits.length,
      online: all.length,
      known: true,
      models: [...new Set(all.map((gpu) => gpu.model))].sort(),
      countries: all.some((gpu) => gpu.country) ? ["IN"] : [],
      nextOffset: fits.length > limit ? limit : null,
    },
  };
}

/** `GET /v1/gpus/{id}`: one of them, or not-found once it's offline. */
export function oneGpu(request: Request, all: Gpu[] = gpus) {
  const gpu = all.find((each) => request.url().includes(each.id));
  return gpu ? { json: gpu } : { status: 404, problem: "not-found" };
}

export const noWait = { waitingFor: null };
export const waiting = {
  waitingFor: {
    gpuMemoryMb: 8_000,
    maxPricePerHour: 900,
    currency: "INR",
    askedAt: "2026-10-13T09:40:00Z",
  },
};

/** The renting pages' own answers, for every API that has them. */
export const gpuApi = (all: Gpu[] = gpus) => ({
  "/v1/gpus/[^/]+": (_call: number, request: Request) => oneGpu(request, all),
  "/v1/gpus": (_call: number, request: Request) => gpuList(request, all),
  "/v1/gpu-wait": { json: noWait },
});
