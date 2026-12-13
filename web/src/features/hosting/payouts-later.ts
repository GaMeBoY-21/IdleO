import { useServiceStatus } from "@/api/status";

/**
 * Whether hosts' earnings are paid later: payouts stay paused, held until a provider's keys are set, while a country is open
 * with payouts off (ADR 0070). Their earnings are still recorded as they earn them.
 */
export function usePayoutsLater(): boolean {
  return useServiceStatus().data?.held.includes("payouts.send") === true;
}
