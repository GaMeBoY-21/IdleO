import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, data } from "./client";
import { ApiError } from "./errors";
import type { components } from "./schema.gen";

export type SavedSecret = components["schemas"]["SavedSecret"];

export const secretKeys = { list: ["secrets"] as const };

/** The names of the person's secrets (ADR 0088); a value is never sent back, to anyone. */
export function useSecrets(enabled = true) {
  return useQuery({ queryKey: secretKeys.list, enabled, queryFn: () => data(api.GET("/v1/secrets")) });
}

/** Saves a secret, or puts a new value in its place. The value goes to the server and is kept nowhere here. */
export function useSaveSecret() {
  const client = useQueryClient();
  return useMutation({
    // Never kept by the query client once it's done: the variables hold the value.
    gcTime: 0,
    mutationFn: ({ name, value }: { name: string; value: string }) =>
      data(api.PUT("/v1/secrets/{name}", { params: { path: { name } }, body: { value } })),
    onSuccess: () => client.invalidateQueries({ queryKey: secretKeys.list }),
  });
}

export function useRemoveSecret() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async (name: string) => {
      const { response, error } = await api.DELETE("/v1/secrets/{name}", { params: { path: { name } } });
      if (!response.ok) {
        throw ApiError.of(response.status, error);
      }
    },
    onSuccess: () => client.invalidateQueries({ queryKey: secretKeys.list }),
  });
}
