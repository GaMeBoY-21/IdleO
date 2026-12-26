import { lazy, Suspense, useEffect } from "react";
import { Link } from "wouter";
import { PageTitle } from "@/components/ui/Headers";
import { isChanging, isLive, useSessions, useTemplates, useWallet } from "@/api/queries";
import { Banner } from "@/components/ui/Banner";
import { Skeleton } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { offeredServices, serviceOf } from "@/lib/catalog";
import { useAfterPaint } from "@/lib/after-first-screen";
import { useWide } from "@/lib/media";
import { useTitle } from "@/lib/title";
import { BookAgainTile, latestSetup } from "./BookAgain";
import { useTopUps } from "@/api/top-ups";
import { CreditTile } from "./CreditTile";
import { FirstRun } from "./FirstRun";
import { RunningTile } from "./RunningTile";
import { LaptopHomeSkeleton } from "./laptop/LaptopHomeSkeleton";
import { MainServiceTile, QuestionTile, WideServiceTile } from "./ServiceTiles";

const QUESTION = "What do you want to run?";

// The laptop's tiles are a chunk of their own, so a phone's first load doesn't carry them (ADR 0018: every byte on the
// first screen counts); a laptop asks for it as Home opens, while the sessions are still loading, and the grid's
// skeleton, the same shape, holds the place until both are there.
const loadLaptopHome = () => import("./laptop/LaptopHome");
const LaptopHome = lazy(() => loadLaptopHome().then((module) => ({ default: module.LaptopHome })));
const NO_CATALOG = { services: [], templates: [] };
// The ask for a rating comes after the first paint, in a chunk of its own, and sits last, so it moves nothing.
const RatingAsk = lazy(() => import("./RatingAsk").then((module) => ({ default: module.RatingAsk })));

/** The tile grid (web/DESIGN.md "Shapes and space"): two columns of 88 px rows on a phone, four of 112 px from 768 px. */
const GRID = "grid grid-cols-2 auto-rows-tile gap-2 md:grid-cols-4 md:auto-rows-tile-lg md:gap-4";
const PHONE_FRAME = "mx-auto flex w-full max-w-page flex-col gap-2 px-4 pt-1 pb-4 md:gap-4 md:px-6 md:pt-2";

/**
 * The renter's home (approved reference `AppHome`): tiles on a grid, each a thing to check or to start. A dark
 * tile for each session that's live, the services (the first volt and tall), credit and what to book again;
 * with nothing running, the first tile is the question, with the services inside it. The order is chosen in code, not
 * by CSS, so what a screen reader reads and the tab order follow what's on screen.
 */
export function Home() {
  useTitle("Home");
  const sessions = useSessions();
  const templates = useTemplates();
  // The credit tile moves while a session can still change it.
  const wallet = useWallet(sessions.data?.sessions.some(isChanging) ?? false);
  const since = staleSince(sessions, templates);
  const wide = useWide();
  const painted = useAfterPaint();
  useEffect(() => {
    if (wide) {
      void loadLaptopHome();
    }
  }, [wide]);

  // Until the sessions and the catalog are known, Home is one skeleton: a live session arriving would push
  // everything under it down. So would the first steps of someone new with no credit, whose words wait for whether
  // any can be added.
  const penniless = sessions.data?.sessions.length === 0 && wallet.data?.availablePaise === 0;
  const topUps = useTopUps(penniless);
  const known = (query: { data?: unknown; isError: boolean }) => query.data !== undefined || query.isError;
  if (!known(sessions) || !known(templates) || (penniless && topUps === "loading")) {
    return wide ? <LaptopHomeSkeleton /> : <HomeSkeleton />;
  }

  const catalog = templates.data ?? NO_CATALOG;
  const list = sessions.data?.sessions ?? [];
  const live = list.filter(isLive);
  const services = offeredServices(catalog);
  const again = latestSetup(list, catalog);
  const ratingAsk = painted && sessions.data && templates.data && (
    <Suspense fallback={null}>
      <RatingAsk sessions={list} catalog={catalog} />
    </Suspense>
  );
  const againName = again
    ? (serviceOf(catalog, again.templateId)?.runningLabel ??
      catalog.templates.find((template) => template.id === again.templateId)?.name ??
      again.templateId)
    : "";

  if (wide) {
    return (
      <Suspense fallback={<LaptopHomeSkeleton />}>
        <LaptopHome
          catalog={catalog}
          sessions={list}
          known={sessions.data !== undefined}
          wallet={wallet}
          ratingAsk={ratingAsk}
          banners={
            <>
              {since !== null && <StaleNotice updatedAt={since} />}
              {live.some((session) => session.lowCredit) && (
                <Banner tone="warning" testId="low-credit">
                  Credit is low. A running session checkpoints and stops when it runs out.
                </Banner>
              )}
              {!templates.data && (
                <ErrorState
                  error={templates.error}
                  what="what you can run"
                  onRetry={() => void templates.refetch()}
                  retrying={templates.isFetching}
                />
              )}
              {!sessions.data && (
                <ErrorState
                  error={sessions.error}
                  what="your sessions"
                  onRetry={() => void sessions.refetch()}
                  retrying={sessions.isFetching}
                />
              )}
            </>
          }
        />
      </Suspense>
    );
  }

  const newcomer = sessions.data !== undefined && list.length === 0;
  return (
    <div className={PHONE_FRAME}>
      {since !== null && <StaleNotice updatedAt={since} />}
      {newcomer && (
        <>
          <div className="flex flex-col gap-1 pt-2">
            <PageTitle tabTitle="Home">Welcome to IdleO</PageTitle>
            <p className="text-small text-ink-muted">
              {penniless
                ? "Rent a GPU by the minute."
                : "Your free credit is ready. Three steps to your first GPU job."}
            </p>
          </div>
          <FirstRun wallet={wallet} sessions={list} catalog={templates.data} primary />
        </>
      )}
      {live.some((session) => session.lowCredit) && (
        <Banner tone="warning" testId="low-credit">
          Credit is low. A running session checkpoints and stops when it runs out.
        </Banner>
      )}
      {!newcomer && (live.length > 0 || !templates.data) && (
        <PageTitle hidden tabTitle="Home">
          {QUESTION}
        </PageTitle>
      )}
      <div className={GRID}>
        {live.map((session) => (
          <RunningTile key={session.id} session={session} catalog={catalog} />
        ))}
        {!templates.data ? (
          <Tile className="col-span-2 row-span-2">
            <ErrorState
              error={templates.error}
              what="what you can run"
              onRetry={() => void templates.refetch()}
              retrying={templates.isFetching}
            />
          </Tile>
        ) : live.length === 0 ? (
          <QuestionTile services={services} newcomer={newcomer} />
        ) : (
          services[0] && <MainServiceTile service={services[0]} />
        )}
        <CreditTile wallet={wallet} wide={again === undefined} />
        {again && <BookAgainTile session={again} name={againName} />}
        {live.length > 0 &&
          services
            .slice(1)
            .map((service, index) => (
              <WideServiceTile key={service.id} service={service} index={index + 1} />
            ))}
        {!sessions.data && (
          <Tile className="col-span-2 row-span-2">
            <ErrorState
              error={sessions.error}
              what="your sessions"
              onRetry={() => void sessions.refetch()}
              retrying={sessions.isFetching}
            />
          </Tile>
        )}
        {sessions.data && list.length > 0 && (
          <Link
            href="/sessions/"
            className="tile-motion col-span-2 hidden items-center justify-between rounded-card border border-hairline bg-surface-1 p-4 text-section md:flex"
          >
            All sessions
            <span aria-hidden="true">→</span>
          </Link>
        )}
      </div>
      {!newcomer && <FirstRun wallet={wallet} sessions={sessions.data?.sessions} catalog={templates.data} />}
      {/* The list is also a tab; here it is one row away from what Home shows of it. */}
      {sessions.data && list.length > 0 && (
        <Link
          href="/sessions/"
          className="flex min-h-touch items-center justify-center rounded-full text-small font-semibold text-ink-subtle hover:text-ink md:hidden"
        >
          All sessions
        </Link>
      )}
      {ratingAsk}
    </div>
  );
}

/** Home's shape before anything is known: the tiles of a home with nothing running, with no words in them. */
function HomeSkeleton() {
  return (
    <div className={PHONE_FRAME}>
      <PageTitle hidden tabTitle="Home">
        {QUESTION}
      </PageTitle>
      <div role="status" aria-label="Loading" data-testid="loading" className={GRID}>
        <Skeleton tile className="col-span-2 row-span-2" />
        <Skeleton tile />
        <Skeleton tile />
        <Skeleton tile className="col-span-2 row-span-2" />
      </div>
    </div>
  );
}
