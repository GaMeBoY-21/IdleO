import {
  keepPreviousData,
  useMutation,
  useQuery,
  useQueryClient,
  type QueryClient,
} from "@tanstack/react-query";
import { api, data } from "./client";
import { ApiError } from "./errors";
import type { components, paths } from "./schema.gen";

/**
 * The GPUs a renter picks from (ADR 0087): `GET /v1/gpus`, read again every 15 seconds while the tab is visible, since
 * laptops come and go; one of them, every 10, while it's looked at or about to be rented; and the one ask to be told when
 * one is free. Looking holds nothing: a GPU is the renter's only once `POST /v1/sessions` says so.
 */
export type Gpu = components["schemas"]["GpuListing"];
export type GpuPage = components["schemas"]["GpuPage"];
export type GpuQuery = NonNullable<paths["/v1/gpus"]["get"]["parameters"]["query"]>;

const LIST_EVERY_MS = 15_000;
const ONE_EVERY_MS = 10_000;

export const gpuKeys = {
  lists: ["gpus"] as const,
  list: (query: GpuQuery) => ["gpus", query] as const,
  one: (id: string) => ["gpu", id] as const,
  wait: ["gpu-wait"] as const,
};

export function useGpus(query: GpuQuery, enabled = true) {
  return useQuery({
    queryKey: gpuKeys.list(query),
    enabled,
    queryFn: () => data(api.GET("/v1/gpus", { params: { query } })),
    // A filter's change keeps the last list on screen until the next arrives, so nothing flickers.
    placeholderData: keepPreviousData,
    refetchInterval: LIST_EVERY_MS,
  });
}

/** A GPU as a list on screen just showed it, so its own page opens with what was pressed. */
function listed(client: QueryClient, id: string): { gpu: Gpu; at: number } | undefined {
  for (const [key, page] of client.getQueriesData<GpuPage>({ queryKey: gpuKeys.lists })) {
    const gpu = page?.gpus.find((each) => each.id === id);
    if (gpu) {
      return { gpu, at: client.getQueryState(key)?.dataUpdatedAt ?? 0 };
    }
  }
  return undefined;
}

export const notOnline = (error: unknown) => error instanceof ApiError && error.status === 404;

export function useGpu(id: string | null) {
  const client = useQueryClient();
  return useQuery({
    queryKey: gpuKeys.one(id ?? ""),
    enabled: id !== null,
    queryFn: () => data(api.GET("/v1/gpus/{id}", { params: { path: { id: id! } } })),
    initialData: () => (id === null ? undefined : listed(client, id)?.gpu),
    initialDataUpdatedAt: () => (id === null ? undefined : listed(client, id)?.at),
    staleTime: 0,
    refetchInterval: ONE_EVERY_MS,
    retry: (failures, error) => failures < 2 && !(error instanceof ApiError && error.status < 500),
  });
}

export function useGpuWait(enabled: boolean) {
  return useQuery({ queryKey: gpuKeys.wait, enabled, queryFn: () => data(api.GET("/v1/gpu-wait")) });
}

/** Asks to be told once, by email and in the app, when a GPU like this is free. */
export function useAskToBeTold() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: components["schemas"]["GpuWaitRequest"]) => data(api.PUT("/v1/gpu-wait", { body })),
    onSuccess: (answer) => client.setQueryData(gpuKeys.wait, answer),
  });
}

export function useStopWaiting() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      await data(api.DELETE("/v1/gpu-wait"));
    },
    onSuccess: () => client.setQueryData(gpuKeys.wait, { waitingFor: null }),
  });
}
