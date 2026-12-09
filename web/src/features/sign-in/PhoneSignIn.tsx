import { useMarkets } from "@/api/markets";
import { askForPhoneCode } from "@/api/ways-in";
import type { PhoneCodeSent } from "@/auth";
import { waysIn } from "@/auth/ways-in";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { likelyCountry } from "@/lib/countries";
import { PhoneForm, type PhoneCountry } from "./PhoneForm";

/** Our own limits first, then the provider texts the code (ADR 0068). */
async function send(phoneNumber: string): Promise<PhoneCodeSent> {
  await askForPhoneCode(phoneNumber);
  return waysIn.signInWithPhone(phoneNumber);
}

/**
 * Signing in with a phone number (ADR 0068), on the renter app only for now: the countries are the open ones
 * that have a calling code. Loaded only when the person picks it, so the sign-in screen never waits for it.
 */
export function PhoneSignIn() {
  const markets = useMarkets();
  if (markets.isPending) {
    return (
      <div className="flex flex-col gap-4" role="status" aria-label="Loading phone sign-in">
        <SkeletonLine size="small" width="w-1/4" />
        <div className="h-control pointer-coarse:h-touch rounded-control border border-hairline bg-surface-1" />
        <div className="h-control pointer-coarse:h-touch rounded-control border border-hairline bg-surface-1" />
      </div>
    );
  }
  if (markets.isError) {
    return (
      <div className="flex flex-col gap-2">
        <Banner tone="danger">Phone sign-in couldn&apos;t load. Try again, or use Google or email.</Banner>
        <Button variant="ghost" large block busy={markets.isFetching} onClick={() => void markets.refetch()}>
          Try again
        </Button>
      </div>
    );
  }
  const countries: PhoneCountry[] = markets.data.countries.flatMap((market) =>
    (market.renting || market.hosting) && market.callingCode
      ? [{ country: market.country, callingCode: market.callingCode }]
      : [],
  );
  if (countries.length === 0) {
    return <Banner tone="info">Phone sign-in isn&apos;t open anywhere yet. Use Google or email.</Banner>;
  }
  return <PhoneForm countries={countries} defaultCountry={likelyCountry()} send={send} />;
}
