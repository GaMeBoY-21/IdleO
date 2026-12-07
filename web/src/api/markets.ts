import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, data } from "./client";
import { keys } from "./queries";

/** Which countries are open (ADR 0066), for the sign-up's country and a page for one that isn't. */
export const useMarkets = (enabled = true) =>
  useQuery({
    queryKey: ["markets"],
    queryFn: () => data(api.GET("/v1/public/markets")),
    staleTime: 10 * 60_000,
    enabled,
  });

/** Keeps an email address to tell when a country opens, and for nothing else. */
export const useJoinWaitlist = () =>
  useMutation({
    mutationFn: (body: { country: string; side: "renting" | "hosting"; email: string }) =>
      data(api.POST("/v1/public/country-waitlist", { body })),
  });

/** Where the account is and how it reads. */
export function useSaveRegion() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: { country?: string; language?: string; timeZone?: string }) =>
      data(api.PUT("/v1/me/region", { body })),
    onSuccess: (me) => client.setQueryData(keys.me, me),
  });
}
