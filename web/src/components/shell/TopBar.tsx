import { Command, Search } from "lucide-react";
import { lazy, Suspense, useEffect, useState, useSyncExternalStore } from "react";
import { Link, useLocation } from "wouter";
import { nav } from "@site/site";
import { NotificationBell } from "./NotificationBell";

const loadPalette = () => import("./CommandPalette");
const CommandPalette = lazy(() => loadPalette().then((module) => ({ default: module.CommandPalette })));

/** Whether this browser is a Mac's, for the palette's hint (the Command key there, Ctrl elsewhere); never on the server. */
const onMac = () => /Mac|iPhone|iPad/.test(navigator.platform);
const noChange = () => () => undefined;

/**
 * The 48 px bar over the content, from 768 px (web/DESIGN.md "Navigation"): breadcrumbs on the left (the destination,
 * then Account's section under it); on the right the site's figure (the renter's credit), the command palette with its
 * hint, and the bell. Under 768 px the header and the tab bar do this.
 */
export function TopBar() {
  const [pathname] = useLocation();
  const [searching, setSearching] = useState(false);
  // The prerendered page says Ctrl; a Mac's browser swaps in its key after hydration, with no mismatch.
  const mac = useSyncExternalStore(noChange, onMac, () => false);
  useEffect(() => {
    const open = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === "k") {
        event.preventDefault();
        setSearching(true);
      }
    };
    window.addEventListener("keydown", open);
    return () => window.removeEventListener("keydown", open);
  }, []);
  const here = nav.destinations.find(({ href }) => nav.isCurrent(pathname, href));
  const section = pathname.startsWith("/account")
    ? nav.accountSections.find(({ href }) => href !== "/account/" && pathname.startsWith(href))
    : undefined;
  const crumbs = pathname.startsWith("/account")
    ? [{ href: "/account/", label: "Account" }, ...(section ? [section] : [])]
    : here
      ? [here]
      : [];
  const Chip = nav.chip;
  return (
    <div className="sticky top-0 z-raised hidden h-header items-center justify-between gap-4 border-b border-hairline bg-canvas px-8 md:flex xl:px-10">
      <nav aria-label="Where you are" className="min-w-0">
        <ol className="flex min-w-0 items-center gap-2 text-button">
          {crumbs.map((crumb, index) => {
            const last = index === crumbs.length - 1;
            return (
              <li key={crumb.href} className="flex min-w-0 items-center gap-2">
                {index > 0 && (
                  <span aria-hidden="true" className="text-ink-tertiary">
                    /
                  </span>
                )}
                {last ? (
                  <span aria-current="page" className="truncate text-ink" title={crumb.label}>
                    {crumb.label}
                  </span>
                ) : (
                  <Link
                    href={crumb.href}
                    className="truncate text-ink-subtle transition-colors duration-press hover:text-ink"
                  >
                    {crumb.label}
                  </Link>
                )}
              </li>
            );
          })}
        </ol>
      </nav>
      <div className="flex shrink-0 items-center gap-2">
        {Chip && <Chip />}
        <button
          type="button"
          onClick={() => setSearching(true)}
          onPointerEnter={() => void loadPalette()}
          onFocus={() => void loadPalette()}
          aria-keyshortcuts="Meta+K Control+K"
          className="flex min-h-control items-center gap-2 rounded-control border border-hairline bg-surface-1 px-2 text-small text-ink-subtle transition-colors duration-press hover:bg-surface-2 hover:text-ink"
        >
          <Search aria-hidden="true" className="size-4" strokeWidth={1.75} />
          <span>Go to</span>
          <kbd className="flex items-center gap-1 rounded-tag border border-hairline bg-surface-2 px-1 font-sans text-caption text-ink-subtle">
            {mac ? <Command aria-label="Command" className="size-3" strokeWidth={2} /> : "Ctrl "}K
          </kbd>
        </button>
        <NotificationBell />
      </div>
      {searching && (
        <Suspense fallback={null}>
          <CommandPalette open={searching} onOpenChange={setSearching} />
        </Suspense>
      )}
    </div>
  );
}
