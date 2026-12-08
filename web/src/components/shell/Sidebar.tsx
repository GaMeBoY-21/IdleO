import { PanelLeftClose, PanelLeftOpen } from "lucide-react";
import { Link, useLocation } from "wouter";
import { brand } from "@/brand/brand";
import { BrandMark, Wordmark } from "@/brand/Wordmark";
import { AppLink } from "@/components/ui/AppLink";
import { config } from "@/config";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";
import { toggleSidebar, useSidebarCollapsed } from "./sidebar-state";
import { UserMenuButton } from "./UserMenuButton";

/**
 * The site's left sidebar, from 768 px (web/DESIGN.md "Navigation"): 240 px on surface-1 with a hairline on its right,
 * collapsible to its icons. The lit-i wordmark (only the dot is volt), the site's destinations (each with the icon its
 * phone tab has, Lucide at 16 px), then at the foot the account's menu and the collapse button. The current destination
 * goes up a step of the ladder with ink text, and a 2 px ink bar at its edge.
 */
export function Sidebar() {
  const [pathname] = useLocation();
  const collapsed = useSidebarCollapsed();
  const icons = new Map(nav.phoneDestinations.map((destination) => [destination.href, destination.icon]));
  const Toggle = collapsed ? PanelLeftOpen : PanelLeftClose;
  const what = collapsed ? "Expand the sidebar" : "Collapse the sidebar";
  // One button: at the top beside the wordmark, or at the foot once collapsed to the icons.
  const toggle = (
    <button
      type="button"
      onClick={toggleSidebar}
      aria-label={what}
      aria-pressed={collapsed}
      title={what}
      className="flex min-h-control min-w-8 items-center justify-center rounded-control text-ink-subtle transition-colors duration-press hover:bg-surface-2 hover:text-ink"
    >
      <Toggle aria-hidden="true" className="size-4" strokeWidth={1.75} />
    </button>
  );
  return (
    <aside
      className={cn(
        "fixed inset-y-0 start-0 z-raised hidden flex-col gap-1 border-e border-hairline bg-surface-1 p-2 md:flex",
        collapsed ? "w-sidebar-icons" : "w-sidebar",
      )}
    >
      <div className={cn("flex h-header items-center justify-between px-2", collapsed && "justify-center")}>
        <Link href="/" className="flex min-h-control items-center text-ink" aria-label={`${brand.name} home`}>
          {collapsed ? <BrandMark className="size-6" /> : <Wordmark className="text-section" />}
        </Link>
        {!collapsed && toggle}
      </div>
      <nav aria-label="Main" className="flex flex-col gap-1 pt-2">
        {nav.destinations.map(({ href, label }) => {
          const current = nav.isCurrent(pathname, href);
          const Icon = icons.get(href);
          return (
            <AppLink
              key={href}
              href={href}
              aria-current={current ? "page" : undefined}
              aria-label={collapsed ? label : undefined}
              title={collapsed ? label : undefined}
              className={cn(
                "relative flex min-h-control items-center gap-2 rounded-control px-2 text-button transition-colors duration-press",
                collapsed && "justify-center",
                current
                  ? "bg-surface-3 text-ink before:absolute before:inset-y-2 before:start-0 before:w-0.5 before:rounded-full before:bg-ink"
                  : "text-ink-subtle hover:bg-surface-2 hover:text-ink",
              )}
            >
              {Icon && <Icon aria-hidden="true" className="size-4 shrink-0" strokeWidth={1.75} />}
              {!collapsed && label}
            </AppLink>
          );
        })}
      </nav>
      <span className="flex-1" />
      {collapsed && toggle}
      {config.deployment === "local" && !collapsed && (
        <p className="rounded-control border border-hairline px-2 py-1 text-caption text-ink-subtle">
          Development build: jobs run on the development runner, simulated.
        </p>
      )}
      <div className="border-t border-hairline pt-2">
        <UserMenuButton place="sidebar" collapsed={collapsed} />
      </div>
    </aside>
  );
}
