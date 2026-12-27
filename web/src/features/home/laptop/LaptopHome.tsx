import type { UseQueryResult } from "@tanstack/react-query";
import type { ReactNode } from "react";
import type { Session, Wallet } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { SectionHeader } from "@/components/ui/Headers";
import { useAfterPaint } from "@/lib/after-first-screen";
import { offeredServices, serviceTypicalCost } from "@/lib/catalog";
import { useTypicalPrices } from "@/api/typical-prices";
import { FirstRun } from "../FirstRun";
import { CreditPanel } from "./CreditPanel";
import { DevelopersPanel } from "./DevelopersPanel";
import { HOME, HomeHeader } from "./LaptopHomeSkeleton";
import { RecentSessions } from "./RecentSessions";
import { ServicesTile } from "./ServicesTile";
import { UsagePanel } from "./UsagePanel";
import { useDropAnywhere } from "./useDropAnywhere";

type Catalog = components["schemas"]["TemplateList"];

/**
 * Home from 768 px (web/DESIGN.md "Overview"). Someone who has run nothing yet is welcomed: the three steps to a first job
 * as a progress line, whose next step is the screen's one primary, then the services and their credit; no empty tiles of
 * zeros. Everyone else: the credit and this month in one strip, the recent sessions (a live one first, with its time and
 * cost so far), then what to start beside the code that does the same. Which GPUs are online is the GPUs screen's, not Home's. Everything
 * after the services is asked for once the screen has painted.
 */
export function LaptopHome({
  catalog,
  sessions,
  known,
  wallet,
  banners,
  ratingAsk,
}: {
  catalog: Catalog;
  sessions: Session[];
  /** Whether the sessions were read: with none because they couldn't be, nobody is taken for someone new. */
  known: boolean;
  wallet: UseQueryResult<Wallet>;
  banners: ReactNode;
  /** The ask for a rating, last, so it arriving moves nothing. */
  ratingAsk?: ReactNode;
}) {
  const painted = useAfterPaint();
  const services = offeredServices(catalog);
  const dropping = useDropAnywhere(services, true);
  const prices = useTypicalPrices(painted);
  const newcomer = known && sessions.length === 0;
  const firstRun = (
    <FirstRun
      wallet={wallet}
      sessions={sessions}
      catalog={catalog}
      primary={newcomer}
      sampleCost={prices.data ? serviceTypicalCost(catalog, "diagnostics", prices.data.classes) : null}
    />
  );
  // A catalog with nothing offered (a pause) leaves the section out rather than a heading over nothing.
  const servicesSection = services.length > 0 && (
    <section aria-labelledby="services-title" className="flex flex-col gap-2">
      <SectionHeader id="services-title">Start a session</SectionHeader>
      <ServicesTile services={services} catalog={catalog} dropping={dropping} prices={prices.data?.classes} />
    </section>
  );
  return (
    <div className={HOME}>
      <HomeHeader newcomer={newcomer} />
      {banners && <div className="flex flex-col gap-2 empty:hidden">{banners}</div>}
      {newcomer ? (
        <>
          {firstRun}
          {servicesSection}
          <div className="figures">
            <CreditPanel wallet={wallet} />
          </div>
        </>
      ) : (
        <>
          <div className="figures">
            <CreditPanel wallet={wallet} />
            <UsagePanel enabled={painted} />
          </div>
          {known && firstRun}
          <RecentSessions sessions={sessions} catalog={catalog} />
          <div className="grid grid-cols-1 gap-8 xl:grid-cols-2">
            {servicesSection}
            <DevelopersPanel />
          </div>
          {ratingAsk}
        </>
      )}
    </div>
  );
}
