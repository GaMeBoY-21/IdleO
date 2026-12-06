import { Link } from "wouter";
import { buttonClasses } from "@/components/ui/Button";
import { PageHeader } from "@/components/ui/Headers";
import { Skeleton } from "@/components/ui/Skeleton";
import { FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";

/** The laptop's Home: a column of rows under the page padding (32 px above, 48 px below), 32 px between them. */
export const HOME = cn(FRAME, "flex flex-col gap-8 pt-4 pb-8 md:pt-8 md:pb-12");

/** Home's shape on a laptop before anything is known: the header, then the services and the rows, the same sizes. */
export function LaptopHomeSkeleton() {
  return (
    <div className={HOME}>
      <HomeHeader />
      <div role="status" aria-label="Loading" className="flex flex-col gap-8">
        <div className="grid cols-cards gap-4">
          <Skeleton tile className="h-service-card" />
          <Skeleton tile className="h-service-card" />
        </div>
        <div className="grid grid-cols-1 gap-8 xl:grid-cols-12">
          <Skeleton tile className="h-recent xl:col-span-8" />
          <Skeleton tile className="h-credit-row xl:col-span-4" />
        </div>
      </div>
    </div>
  );
}

/**
 * Home's header: for someone who has run nothing yet a welcome, whose one primary is the first step below it; for
 * everyone else the question, with "Book a GPU" as the one primary. One line under the title either way, so the header
 * is the same height while it loads and after.
 */
export function HomeHeader({ newcomer = false }: { newcomer?: boolean }) {
  return (
    <PageHeader
      id="question"
      title={newcomer ? "Welcome to IdleO" : "What do you want to run?"}
      tabTitle="Home"
      description={
        newcomer
          ? "Your free credit is ready. Three steps and your first job is running on a GPU."
          : "Pick a service, or drop a folder anywhere on this page."
      }
      action={
        <Link href="/book/" className={buttonClasses(newcomer ? "secondary" : "primary")}>
          Book a GPU
        </Link>
      }
    />
  );
}
