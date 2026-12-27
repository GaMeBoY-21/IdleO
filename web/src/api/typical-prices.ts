import { useQuery } from "@tanstack/react-query";
import { api, data } from "./client";

/**
 * The typical price an hour of each GPU size, from the same figures the website shows: a service's typical cost on the renter
 * app, and what a smaller card is suggested on the host site. Never in a first paint.
 */
export function useTypicalPrices(enabled: boolean) {
  return useQuery({
    queryKey: ["typical-prices"],
    enabled,
    staleTime: 10 * 60_000,
    queryFn: () => data(api.GET("/v1/public/availability")),
  });
}
