import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, apiFetch, data } from "./client";
import { ApiError } from "./errors";
import type { components } from "./schema.gen";
import { config } from "@/config";
import { deletionKeys } from "./privacy";
import { PAYOUT_DETAILS_KEY, payoutDetailsQuery } from "./pan";

export type PayoutSummary = components["schemas"]["PayoutSummary"];
export type PendingEarning = components["schemas"]["PendingEarning"];
export type PayoutView = components["schemas"]["PayoutView"];
export type PayoutDetails = components["schemas"]["PayoutDetails"];
export type PanView = components["schemas"]["PanView"];
export type UpiView = components["schemas"]["UpiView"];

/**
 * A host's payouts (ADR 0040): what's pending and available, their payouts, and where payouts go. Money is only what
 * the server last returned: nothing is counted or moved on the client.
 */
export const PAYOUTS_PAGE = 20;
/** How often a UPI ID check RazorpayX hasn't answered yet is asked about again. */
export const CHECKING_POLL_MS = 3_000;

export const payoutKeys = {
  summary: ["payouts", "summary"] as const,
  history: ["payouts", "history"] as const,
  details: PAYOUT_DETAILS_KEY,
};

export function usePayoutSummary(enabled = true) {
  return useQuery({
    queryKey: payoutKeys.summary,
    enabled,
    queryFn: () => data(api.GET("/v1/payouts/summary")),
  });
}

/** The host's payouts, newest first, a page at a time. */
export function usePayoutHistory(enabled = true) {
  return useInfiniteQuery({
    queryKey: payoutKeys.history,
    enabled,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/payouts", {
          params: { query: { limit: PAYOUTS_PAGE, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
  });
}

/** Where payouts go; asked again every few seconds while a check is still with the bank. */
export function usePayoutDetails(enabled = true) {
  return useQuery({
    ...payoutDetailsQuery,
    enabled,
    refetchInterval: (query) =>
      query.state.data?.latestCheck?.state === "checking" ? CHECKING_POLL_MS : false,
  });
}

/**
 * Asks RazorpayX who a UPI ID belongs to. `idempotencyKey` belongs to the UPI ID as typed, so a repeat after a lost
 * answer is the same check, not a second penny drop.
 */
export function useCheckUpi() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (variables: { vpa: string; idempotencyKey: string }) =>
      data(
        api.POST("/v1/payout-details/upi-checks", {
          params: { header: { "Idempotency-Key": variables.idempotencyKey } },
          body: { vpa: variables.vpa },
        }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: payoutKeys.details }),
  });
}

/** Makes a check where payouts go: needs a sign-in in the last 10 minutes (`fresh-sign-in-required` otherwise). */
export function useConfirmUpi() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (id: string) =>
      data(api.POST("/v1/payout-details/upi-checks/{id}/confirm", { params: { path: { id } } })),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: payoutKeys.details });
      void client.invalidateQueries({ queryKey: payoutKeys.summary });
    },
  });
}

/** Outside India (ADR 0066): says who the host is; the answer is Stripe's page for them, to go to at once. */
export function useStartOnboarding() {
  return useMutation({
    mutationFn: (body: { name: string; taxType?: string; taxNumber?: string }) =>
      data(api.POST("/v1/payout-details/onboarding", { body })),
  });
}

/** Back from Stripe's pages: the server asks Stripe how the account stands. */
export function useCheckOnboarding() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: () => data(api.POST("/v1/payout-details/onboarding/check")),
    onSuccess: (details) => {
      client.setQueryData(payoutKeys.details, details);
      void client.invalidateQueries({ queryKey: payoutKeys.summary });
    },
  });
}

/** Gives up every unpaid earning in writing, to delete the account without a UPI ID. */
export function useForfeit() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (statement: string) => data(api.POST("/v1/payouts/forfeit", { body: { statement } })),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: payoutKeys.summary });
      void client.invalidateQueries({ queryKey: deletionKeys.standing });
    },
  });
}

/** Saves a year's or a month's statement, fetched with the host's token when they choose it, never before. */
export async function downloadStatement(
  period: { year: string } | { month: string },
  format: "pdf" | "csv",
): Promise<void> {
  const [kind, name] = "month" in period ? ["month", period.month] : ["year", period.year];
  const response = await apiFetch(
    new Request(`${config.apiUrl}/v1/payouts/statement?${kind}=${encodeURIComponent(name)}&format=${format}`),
  );
  if (!response.ok) {
    throw ApiError.of(response.status, await response.json().catch(() => undefined));
  }
  const url = URL.createObjectURL(await response.blob());
  try {
    const link = document.createElement("a");
    link.href = url;
    link.download = `idleo-payouts-${name}.${format}`;
    link.click();
  } finally {
    URL.revokeObjectURL(url);
  }
}
