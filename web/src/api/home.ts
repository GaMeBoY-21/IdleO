import { useQuery } from "@tanstack/react-query";
import { api, data } from "./client";
import type { components } from "./schema.gen";

/**
 * What the renter app's Home asks for besides the account, the sessions and the credit (ADR 0058): this month's use. It
 * isn't in a first paint.
 */
export type MonthUsage = components["schemas"]["MonthUsage"];

export function useUsage(enabled: boolean) {
  return useQuery({ queryKey: ["usage"], enabled, queryFn: () => data(api.GET("/v1/usage")) });
}
