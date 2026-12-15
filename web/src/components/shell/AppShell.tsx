import { ChevronLeft } from "lucide-react";
import { Toasts } from "@/components/shell/Toasts";
import { PageHeader, type Crumb } from "@/components/ui/Headers";
import { Link, useLocation } from "wouter";
import type { ReactNode } from "react";
import { brand } from "@/brand/brand";
import { Wordmark } from "@/brand/Wordmark";
import { AppLink } from "@/components/ui/AppLink";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";
import { NotificationBanners } from "./NotificationBanners";
import { NotificationBell } from "./NotificationBell";
import { StatusBanners } from "./StatusBanners";
import { Sidebar } from "./Sidebar";
import { sidebarPush, useSidebarCollapsed } from "./sidebar-state";
import { FRAME } from "./Layout";
import { TopBar } from "./TopBar";
import { UserMenuButton } from "./UserMenuButton";

/**
 * The frame around every signed-in screen (web/DESIGN.md "Navigation"). From 768 px: the left sidebar and the content
 * beside it. On a phone: a header with the wordmark and the bell, and a floating tab bar of the five most used
 * destinations and "More" (src/sites/<site>/site.ts); Book and the session screen are flows there, full screen with their own back button. The
 * frame never changes between pages, so switching pages swaps only the content.
 */
export function AppShell({ children }: { children: ReactNode }) {
  const [pathname] = useLocation();
  const flow = nav.isFlow(pathname);
  const collapsed = useSidebarCollapsed();
  return (
    <div className={cn("laptop-dense flex min-h-dvh flex-col", sidebarPush(collapsed))}>
      <a
        href="#main"
        className="sr-only z-toast rounded-control border border-hairline-strong bg-surface-2 px-4 py-2 focus:not-sr-only focus:fixed focus:top-2 focus:start-2"
      >
        Skip to content
      </a>
      <Sidebar />
      <TopBar />
      <header
        className={cn("sticky top-0 z-raised border-b border-hairline bg-canvas md:hidden", flow && "hidden")}
      >
        <div className="flex h-header items-center justify-between gap-6 px-4">
          <Link href="/" className="flex min-h-touch items-center text-ink" aria-label={`${brand.name} home`}>
            <Wordmark className="text-section" />
          </Link>
          <NotificationBell />
        </div>
      </header>
      <StatusBanners />
      <NotificationBanners />
      <main id="main" className={cn("flex w-full flex-1 flex-col", !flow && "pb-clear-nav md:pb-0")}>
        {children}
      </main>
      <Toasts />
      <nav
        aria-label="Main"
        className={cn(
          "fixed inset-x-0 bottom-0 z-raised border-t border-hairline bg-surface-1 pb-safe md:hidden",
          flow && "hidden",
        )}
      >
        <ul className="grid h-14 grid-cols-6">
          {nav.phoneDestinations.map(({ href, label, icon: Icon }) => {
            const current = nav.isCurrent(pathname, href);
            return (
              <li key={href} className="flex">
                <AppLink
                  href={href}
                  aria-current={current ? "page" : undefined}
                  className={cn(
                    "relative flex flex-1 flex-col items-center justify-center gap-1",
                    current ? "text-ink" : "text-ink-subtle",
                  )}
                >
                  <Icon aria-hidden="true" className="size-5" strokeWidth={current ? 2 : 1.75} />
                  <span className="text-caption">{label}</span>
                </AppLink>
              </li>
            );
          })}
          <li className="flex">
            <UserMenuButton place="tab" />
          </li>
        </ul>
      </nav>
    </div>
  );
}

/** The frame with nothing in it yet, while sign-in state loads: the same sidebar's width, the same header's height. */
export function ShellSkeleton({ children }: { children?: ReactNode }) {
  const collapsed = useSidebarCollapsed();
  return (
    <div className={cn("flex min-h-dvh flex-col", sidebarPush(collapsed))} aria-busy="true">
      <div
        className={cn(
          "fixed inset-y-0 start-0 hidden border-e border-hairline bg-surface-1 md:block",
          collapsed ? "w-sidebar-icons" : "w-sidebar",
        )}
      />
      <div className="h-header bg-canvas" />
      <div className="flex w-full flex-1 flex-col">{children}</div>
    </div>
  );
}

/**
 * A list screen's content (Notifications; Account and the lists use their own frames on a laptop): one column the
 * width of a form, at the start of the page's one content width, with the page margins; its headline big.
 */
export function Page({ title, trail, children }: { title: string; trail?: Crumb[]; children: ReactNode }) {
  return (
    <div className={cn(FRAME, "pt-4 pb-8 md:pt-8 md:pb-12")}>
      <div className="flex w-full max-w-form flex-col gap-6 xl:max-w-none">
        <PageHeader title={title} trail={trail} />
        {children}
      </div>
    </div>
  );
}

/** A flow's back button on a phone (Book, the session screen), where the bars give way to the flow. */
export function FlowHeader({ back, title }: { back: string; title?: string }) {
  return (
    <div className="flex h-header items-center gap-2 px-4 md:hidden">
      <Link
        href={back}
        aria-label="Back"
        className="flex size-touch shrink-0 items-center justify-center rounded-control border border-hairline bg-surface-1"
      >
        <ChevronLeft aria-hidden="true" className="size-5" strokeWidth={2} />
      </Link>
      {title && (
        <span className="truncate text-card" title={title}>
          {title}
        </span>
      )}
    </div>
  );
}
