import type { ReactNode } from "react";
import { Page } from "@/components/shell/AppShell";
import { cn } from "@/lib/cn";
import { useWide } from "@/lib/media";
import type { Crumb } from "@/components/ui/Headers";

/**
 * The frame of Account and the screens under it (web/DESIGN.md "Settings"): a titled page. From 768 px the sidebar holds
 * Account's sections (components/shell/Sidebar.tsx) and the bar over the page says where this is, so the page doesn't say
 * it twice; on a phone the way up is its breadcrumbs.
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
  return (
    <Page title={title} trail={wide ? undefined : trail}>
      {/* The screen's own layout (a grid, for some) is its content's, never the header's. */}
      <div className={cn("flex min-w-0 flex-col gap-8", className)}>{children}</div>
    </Page>
  );
}
