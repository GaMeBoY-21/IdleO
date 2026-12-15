import { Link } from "wouter";
import { buttonClasses } from "@/components/ui/Button";
import { PageHeader } from "@/components/ui/Headers";
import { Skeleton } from "@/components/ui/Skeleton";
import { FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";

/** The laptop's Home: a column of rows under the page padding (32 px above, 48 px below), 32 px between them. */
export const HOME = cn(FRAME, "flex flex-col gap-8 pt-4 pb-8 md:pt-8 md:pb-12");

/**
 * The top row: the credit and this month, two cards of one height (the taller one's), side by side from a small laptop; on a
 * tablet one above the other, as this month's figure and its bars don't fit half its width.
 */
export const TOP_ROW = "grid grid-cols-1 gap-4 lg:grid-cols-2";

/** Home's shape on a laptop before anything is known: the header, then the top row, the services and the table. */
export function LaptopHomeSkeleton() {
  return (
    <div className={HOME}>
      <HomeHeader />
      <div role="status" aria-label="Loading" data-testid="loading" className="flex flex-col gap-8">
        <div className={TOP_ROW}>
          <Skeleton tile className="h-home-panel xl:h-home-panel-xl" />
          <Skeleton tile className="h-home-panel xl:h-home-panel-xl" />
        </div>
        <div className="grid cols-cards gap-4">
          <Skeleton tile className="h-service-card" />
          <Skeleton tile className="h-service-card" />
        </div>
        <Skeleton tile className="h-recent" />
      </div>
    </div>
  );
}

/**
 * Home's header: "Home", or for someone who has run nothing yet a welcome, whose one primary is the first step below it;
 * for everyone else "Book a GPU" is the one primary. The sidebar already says where you are, so nothing explains it.
 */
export function HomeHeader({ newcomer = false }: { newcomer?: boolean }) {
  return (
    <PageHeader
      id="question"
      title={newcomer ? "Welcome to IdleO" : "Home"}
      tabTitle="Home"
      action={
        <Link href="/book/" className={buttonClasses(newcomer ? "secondary" : "primary")}>
          Book a GPU
        </Link>
      }
    />
  );
}
