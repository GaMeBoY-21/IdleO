import { Search } from "lucide-react";
import { lazy, Suspense, useEffect, useState, useSyncExternalStore } from "react";
import { useLocation } from "wouter";
import { Breadcrumbs } from "@/components/ui/Headers";
import { nav } from "@site/site";
import { cn } from "@/lib/cn";
import { FRAME } from "./Layout";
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
      const target = event.target as HTMLElement;
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === "k") {
        event.preventDefault();
        setSearching(true);
      } else if (event.key === "/" && !target.closest("input,textarea,select,[contenteditable]")) {
        // `/` goes to the page's search, or the palette where a page has none.
        event.preventDefault();
        const search = document.querySelector<HTMLInputElement>("[role=search] input");
        if (search) {
          search.focus();
        } else {
          setSearching(true);
        }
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
  const last = crumbs.at(-1);
  const Chip = nav.chip;
  return (
    <div className="sticky top-0 z-raised hidden h-header border-b border-hairline bg-canvas md:block">
      <div className={cn(FRAME, "flex h-full items-center justify-between gap-4")}>
        {last ? (
          <Breadcrumbs trail={crumbs.slice(0, -1)} current={last.label} label="Where you are" />
        ) : (
          <span />
        )}
        <div className="flex shrink-0 items-center gap-2">
          {Chip && <Chip />}
          <button
            type="button"
            onClick={() => setSearching(true)}
            onPointerEnter={() => void loadPalette()}
            onFocus={() => void loadPalette()}
            aria-keyshortcuts="Meta+K Control+K /"
            className="flex min-h-control items-center gap-2 rounded-control border border-hairline bg-surface-1 px-2 text-small text-ink-subtle transition-colors duration-press hover:bg-surface-2 hover:text-ink"
          >
            <Search aria-hidden="true" className="size-4" strokeWidth={1.75} />
            <span>Go to</span>
            <kbd className="flex items-center gap-1 rounded-tag border border-hairline bg-surface-2 px-1 font-sans text-caption text-ink-subtle">
              {mac ? "Cmd" : "Ctrl"} K
            </kbd>
          </button>
          <NotificationBell panel />
        </div>
      </div>
      {searching && (
        <Suspense fallback={null}>
          <CommandPalette open={searching} onOpenChange={setSearching} />
        </Suspense>
      )}
    </div>
  );
}
