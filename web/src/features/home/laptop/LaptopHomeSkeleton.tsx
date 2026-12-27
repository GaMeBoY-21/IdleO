import { Link } from "wouter";
import { buttonClasses } from "@/components/ui/Button";
import { PageHeader } from "@/components/ui/Headers";
import { Skeleton } from "@/components/ui/Skeleton";
import { FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";

/** The laptop's Home: a column of rows under the page padding (24 px above, 48 px below), 32 px between them. */
export const HOME = cn(FRAME, "flex flex-col gap-8 pt-4 pb-8 md:pt-6 md:pb-12");

/** Home's shape on a laptop before anything is known: the header, then the figures, the table and what to start. */
export function LaptopHomeSkeleton() {
  return (
    <div className={HOME}>
      <HomeHeader />
      <div role="status" aria-label="Loading" data-testid="loading" className="flex flex-col gap-8">
        <Skeleton tile className="h-home-figures" />
        <Skeleton tile className="h-recent" />
        <div className="grid grid-cols-1 gap-8 xl:grid-cols-2">
          <Skeleton tile className="h-service-card" />
          <Skeleton tile className="h-service-card" />
        </div>
      </div>
    </div>
  );
}

/**
 * Home's header: "Home", or for someone who has run nothing yet a welcome, whose one primary is the first step below it;
 * for everyone else "Pick a GPU" is the one primary. The sidebar already says where you are, so nothing explains it.
 */
export function HomeHeader({ newcomer = false }: { newcomer?: boolean }) {
  return (
    <PageHeader
      id="question"
      title={newcomer ? "Welcome to IdleO" : "Home"}
      tabTitle="Home"
      action={
        <Link href="/browse/" className={buttonClasses(newcomer ? "secondary" : "primary")}>
          Pick a GPU
        </Link>
      }
    />
  );
}
