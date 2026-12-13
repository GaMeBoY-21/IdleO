import { useQuery } from "@tanstack/react-query";
import { ADMIN, adminApi, adminData } from "./api";
import { useCan } from "./permissions";

/** The inbox's counts (mine, unassigned, past their target): the sidebar's and the control room's, one request. */
export function useQueueCounts() {
  const can = useCan();
  return useQuery({
    queryKey: [ADMIN, "queue-counts"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/queue/counts")),
    enabled: can("queues.read"),
    refetchInterval: 60_000,
  });
}

/** The approvals waiting for a decision: the sidebar's and the control room's, one request. */
export function useApprovalsWaiting() {
  const can = useCan();
  return useQuery({
    queryKey: [ADMIN, "approvals-count"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/approvals/count")),
    enabled: can("approvals.read"),
    refetchInterval: 60_000,
  });
}
