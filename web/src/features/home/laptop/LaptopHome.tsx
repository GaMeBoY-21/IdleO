import type { UseQueryResult } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { isLive, type Session, type Wallet } from "@/api/queries";
import type { components } from "@/api/schema.gen";
import { SectionHeader } from "@/components/ui/Headers";
import { useAfterPaint } from "@/lib/after-first-screen";
import { offeredServices, serviceTypicalCost } from "@/lib/catalog";
import { useTypicalPrices } from "@/api/home";
import { RunningTile } from "../RunningTile";
import { FirstRun } from "../FirstRun";
import { CreditPanel } from "./CreditPanel";
import { DevelopersPanel } from "./DevelopersPanel";
import { FreeGpus } from "./FreeGpus";
import { HOME, HomeHeader } from "./LaptopHomeSkeleton";
import { RecentSessions } from "./RecentSessions";
import { ServicesTile } from "./ServicesTile";
import { UsagePanel } from "./UsagePanel";
import { useDropAnywhere } from "./useDropAnywhere";

type Catalog = components["schemas"]["TemplateList"];

/**
 * Home from 768 px (web/DESIGN.md "New users", "Layout"). Someone who has run nothing yet is welcomed: the three steps
 * to a first job as a progress line, whose next step is the screen's one primary, then the services, the GPUs online and
 * their free credit; no empty tiles of zeros. Everyone else: what's running, the services, the recent sessions beside
 * the credit and this month, then the GPUs online and the code panel. Sections are grouped by space and headings; a
 * card holds one thing. Everything after the services is asked for once the screen has painted.
 */
export function LaptopHome({
  catalog,
  sessions,
  known,
  wallet,
  banners,
}: {
  catalog: Catalog;
  sessions: Session[];
  /** Whether the sessions were read: with none because they couldn't be, nobody is taken for someone new. */
  known: boolean;
  wallet: UseQueryResult<Wallet>;
  banners: ReactNode;
}) {
  const painted = useAfterPaint();
  const services = offeredServices(catalog);
  const dropping = useDropAnywhere(services, true);
  const prices = useTypicalPrices(painted);
  const live = sessions.filter(isLive);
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
  const servicesSection = (
    <section aria-labelledby={newcomer ? "services-title" : undefined} className="flex flex-col gap-2">
      {newcomer && (
        <SectionHeader id="services-title" description="Or drop a folder anywhere on this page.">
          What do you want to run?
        </SectionHeader>
      )}
      <ServicesTile services={services} catalog={catalog} dropping={dropping} prices={prices.data?.classes} />
    </section>
  );
  return (
    <div className={HOME}>
      {banners && <div className="flex flex-col gap-2">{banners}</div>}
      <HomeHeader newcomer={newcomer} />
      {newcomer ? (
        <>
          {firstRun}
          {servicesSection}
          <div className="grid grid-cols-1 items-start gap-8 xl:grid-cols-12">
            <div className="xl:col-span-8">
              <FreeGpus enabled={painted} />
            </div>
            <div className="xl:col-span-4">
              <CreditPanel wallet={wallet} />
            </div>
          </div>
        </>
      ) : (
        <>
          {live.length > 0 && (
            <div className="grid cols-panels gap-4">
              {live.map((session) => (
                <RunningTile key={session.id} session={session} catalog={catalog} wide />
              ))}
            </div>
          )}
          {servicesSection}
          {known && firstRun}
          <div className="grid grid-cols-1 items-start gap-8 xl:grid-cols-12">
            <div className="flex min-w-0 flex-col gap-8 xl:col-span-8">
              <RecentSessions sessions={sessions} catalog={catalog} />
              <FreeGpus enabled={painted} />
              <DevelopersPanel />
            </div>
            <div className="flex flex-col gap-4 xl:col-span-4">
              <CreditPanel wallet={wallet} />
              <UsagePanel enabled={painted} />
            </div>
          </div>
        </>
      )}
    </div>
  );
}
