import { Fragment, useSyncExternalStore, type ReactNode } from "react";
import { onRegionChange, region } from "@/lib/region";

/** The pages are drawn ahead of time as India reads them. */
const DRAWN = region();

/**
 * Draws the app again when the account's currency or language turns out to be another than it was drawn with (ADR 0066): once,
 * on a first visit from outside India. Every screen then simply calls formatMoney.
 */
export function InRegion({ children }: { children: ReactNode }) {
  const { currency, language } = useSyncExternalStore(onRegionChange, region, () => DRAWN);
  return <Fragment key={`${currency} ${language}`}>{children}</Fragment>;
}
