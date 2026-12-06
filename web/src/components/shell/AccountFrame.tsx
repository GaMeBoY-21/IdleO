import { lazy, Suspense, useEffect, type ReactNode } from "react";
import { Page } from "@/components/shell/AppShell";
import { FIT_FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";
import { Skeleton } from "@/components/ui/Skeleton";
import { useWide } from "@/lib/media";
import type { Crumb } from "@/components/ui/Headers";

// The rail (the person, the sections, the theme) is drawn only from 768 px, so it is a chunk of its own: a phone's
// first load, and every screen's, doesn't carry it. A laptop asks for it as the screen opens.
const loadRail = () => import("./AccountRail");
const AccountRail = lazy(() => loadRail().then((module) => ({ default: module.AccountRail })));

/**
 * The frame of Account and the screens under it (web/DESIGN.md "Laptop layout"): on a phone a titled page, as every
 * list is; from 768 px a settings layout, the sections' list on the left and the screen's rows beside it. What the avatar's menu held on a phone is here on a laptop, where the avatar is a link.
 */
export function AccountFrame({
  title,
  trail,
  children,
  className,
}: {
  /** The screen's heading, over its content at every width. */
  title: string;
  /** The pages above it, as breadcrumbs: Account, for a screen under it. */
  trail?: Crumb[];
  children: ReactNode;
  className?: string;
}) {
  const wide = useWide();
  useEffect(() => {
    if (wide) {
      void loadRail();
    }
  }, [wide]);
  if (!wide) {
    return (
      <Page title={title} trail={trail}>
        {children}
      </Page>
    );
  }
  return (
    <Suspense
      fallback={
        // The settings layout's shape: the sections' list beside the page, so nothing moves when the rail arrives.
        <div className={cn(FIT_FRAME, "grid grid-cols-1 gap-8 xl:cols-rail-sm")}>
          <Skeleton tile className="h-48" />
          <Skeleton tile className="h-panel max-w-form" />
        </div>
      }
    >
      <AccountRail title={title} trail={trail} className={className}>
        {children}
      </AccountRail>
    </Suspense>
  );
}
