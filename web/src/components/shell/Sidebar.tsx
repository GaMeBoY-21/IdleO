import { ChevronLeft, PanelLeftClose, PanelLeftOpen } from "lucide-react";
import { Link, useLocation } from "wouter";
import { brand } from "@/brand/brand";
import { BrandMark, Wordmark } from "@/brand/Wordmark";
import { AppLink } from "@/components/ui/AppLink";
import { cn } from "@/lib/cn";
import type { SiteNav } from "@/sites/types";
import { nav } from "@site/site";
import { inAccount, toggleSidebar, useSidebarCollapsed } from "./sidebar-state";
import { UserMenuButton } from "./UserMenuButton";

/**
 * The site's left sidebar, from 768 px (web/DESIGN.md "Navigation"): 240 px on surface-1 with a hairline on its right,
 * collapsible to its icons. The lit-i wordmark (only the dot is volt), the site's destinations (each with the icon its
 * phone tab has, Lucide at 16 px), then at the foot the account's menu and the collapse button. The current destination
 * goes up a step of the ladder with ink text. In Account the sidebar is Account's own: the way back at its top, then its
 * sections, so there's never a list of places beside another.
 */
export function Sidebar() {
  const [pathname] = useLocation();
  const collapsed = useSidebarCollapsed();
  const account = inAccount(pathname);
  const places: SiteNav["destinations"] = account ? nav.accountSections : nav.destinations;
  // A destination with no tab of its own on a phone has its icon on its menu item.
  const icons = new Map([...nav.phoneDestinations, ...nav.menuItems].map((item) => [item.href, item.icon]));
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
      className="side-item justify-center"
    >
      <Toggle aria-hidden="true" className="size-4" strokeWidth={1.75} />
    </button>
  );
  return (
    <aside className={cn("side-bar", collapsed ? "w-sidebar-icons" : "w-sidebar")}>
      <div className={cn("flex h-header items-center justify-between px-2", collapsed && "justify-center")}>
        {account ? (
          <Link href="/" className="side-item -ms-2">
            <ChevronLeft aria-hidden="true" className="size-4 rtl:-scale-x-100" strokeWidth={1.75} />
            Back to {brand.name}
          </Link>
        ) : (
          <>
            <Link
              href="/"
              className="flex min-h-control items-center text-ink"
              aria-label={`${brand.name} home`}
            >
              {collapsed ? <BrandMark className="size-6" /> : <Wordmark className="text-section" />}
            </Link>
            {!collapsed && toggle}
          </>
        )}
      </div>
      <nav
        aria-label={account ? "Account" : "Main"}
        data-testid={account ? "account-rail" : "sidebar-nav"}
        className="flex flex-col gap-1 pt-2"
      >
        {places.map(({ href, label, badge: Badge }) => {
          const current = href === "/account/" ? pathname === href : nav.isCurrent(pathname, href);
          const Icon = icons.get(href);
          return (
            <AppLink
              key={href}
              href={href}
              aria-current={current ? "page" : undefined}
              aria-label={collapsed ? label : undefined}
              title={collapsed ? label : undefined}
              className={cn("side-item", collapsed && "justify-center")}
            >
              {Icon && <Icon aria-hidden="true" className="size-4 shrink-0" strokeWidth={1.75} />}
              {!collapsed && label}
              {Badge && <Badge />}
            </AppLink>
          );
        })}
      </nav>
      <span className="flex-1" />
      {collapsed && toggle}
      <div className="border-t border-hairline pt-2">
        <UserMenuButton place="sidebar" collapsed={collapsed} />
      </div>
    </aside>
  );
}
