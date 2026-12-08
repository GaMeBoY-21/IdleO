import type { ReactNode } from "react";
import { Link, useLocation } from "wouter";
import { PageHeader, type Crumb } from "@/components/ui/Headers";
import { signOut } from "@/auth";
import { FIT_FRAME } from "@/components/shell/Layout";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";

/**
 * Account's laptop frame (web/DESIGN.md "Account"): a settings layout, the sections as a plain list on the left that
 * stays in view, Sign out at its foot, and the section's rows beside it, at most a form's width.
 */
export function AccountRail({
  title,
  trail,
  children,
  className,
}: {
  title: string;
  trail?: Crumb[];
  children: ReactNode;
  className?: string;
}) {
  return (
    <div className={cn(FIT_FRAME, "grid grid-cols-1 gap-8 xl:cols-rail-sm")}>
      <div className="flex flex-col gap-4 xl:sticky xl:top-20 xl:self-start">
        <SectionNav />
        <button
          type="button"
          onClick={() => void signOut()}
          className="flex min-h-control items-center rounded-control px-2 text-start text-button text-ink-subtle transition-colors duration-press hover:bg-surface-2 hover:text-ink"
        >
          Sign out
        </button>
      </div>
      <div className="flex min-w-0 max-w-form flex-col gap-6">
        <PageHeader title={title} trail={trail} />
        {/* The screen's own layout (a grid, for some) is its content's, never the header's. */}
        <div className={cn("flex flex-col gap-4", className)}>{children}</div>
      </div>
    </div>
  );
}

function SectionNav() {
  const [pathname] = useLocation();
  return (
    <nav aria-label="Account" className="flex flex-col gap-1">
      {nav.accountSections.map(({ href, label }) => {
        const current = pathname === href || (href === "/account/" && pathname === "/account");
        return (
          <Link
            key={href}
            href={href}
            aria-current={current ? "page" : undefined}
            className={cn(
              "flex min-h-control items-center rounded-control px-2 text-button transition-colors duration-press pointer-coarse:min-h-touch",
              current ? "bg-surface-3 text-ink" : "text-ink-subtle hover:bg-surface-2 hover:text-ink",
            )}
          >
            {label}
          </Link>
        );
      })}
    </nav>
  );
}
