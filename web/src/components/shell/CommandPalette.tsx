import { CornerDownLeft, Search, type LucideIcon } from "lucide-react";
import { useId, useMemo, useState } from "react";
import { useLocation } from "wouter";
import { useTopUps } from "@/api/top-ups";
import { Sheet } from "@/components/ui/Sheet";
import { cn } from "@/lib/cn";
import { commands } from "@site/commands";
import { nav } from "@site/site";
import { signOut } from "@/auth";
import { config } from "@/config";
import { applyThemeChoice } from "@/design/theme";

/** One of a palette's actions: a page it opens, or what it does there and then; `needs` leaves it out until it can. */
export type Command = { label: string; needs?: "top-ups" } & ({ href: string } | { run: () => void });

/** What every site's palette can do: its theme, and signing out. */
const everywhere: Command[] = [
  { label: "Light theme", run: () => applyThemeChoice("light", config.siteUrl) },
  { label: "Dark theme", run: () => applyThemeChoice("dark", config.siteUrl) },
  { label: "Match my device's theme", run: () => applyThemeChoice("system", config.siteUrl) },
  { label: "Sign out", run: () => void signOut() },
];

interface Place {
  href?: string;
  run?: () => void;
  label: string;
  group: string;
  icon?: LucideIcon | undefined;
}

/** Everywhere the palette can take you on this site, its destinations then Account's sections, and what it can do. */
function places(topUps: boolean): Place[] {
  const icons = new Map([...nav.phoneDestinations, ...nav.menuItems].map((item) => [item.href, item.icon]));
  const go = nav.destinations.map(({ href, label }) => ({
    href,
    label,
    group: "Go to",
    icon: icons.get(href),
  }));
  const account = [
    { href: "/account/", label: "Account", group: "Account" },
    ...nav.accountSections
      .filter(({ href }) => href !== "/account/")
      .map(({ href, label }) => ({ href, label, group: "Account" })),
  ];
  const actions = [...commands, ...everywhere]
    .filter((command) => command.needs !== "top-ups" || topUps)
    .map((command) => ({ ...command, group: "Do" }));
  return [...go, ...actions, ...account];
}

/**
 * The command palette (web/DESIGN.md "Navigation"), ⌘K or Ctrl-K anywhere: type to find a page of this site or a common
 * action, the arrow keys to choose, Enter to go. Its code arrives only when it's first opened.
 */
export function CommandPalette({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  return (
    <Sheet open={open} onOpenChange={onOpenChange} title="Go to" titleHidden fullOnPhone>
      {open && <PaletteBox close={() => onOpenChange(false)} />}
    </Sheet>
  );
}

function PaletteBox({ close }: { close: () => void }) {
  const [, navigate] = useLocation();
  const [query, setQuery] = useState("");
  const [active, setActive] = useState(0);
  const listId = useId();
  const topUps = useTopUps() === "open";
  const all = useMemo(() => places(topUps), [topUps]);
  const found = useMemo(() => {
    const words = query.trim().toLowerCase();
    return words ? all.filter(({ label }) => label.toLowerCase().includes(words)) : all;
  }, [all, query]);
  const go = (place: Place | undefined) => {
    if (place) {
      close();
      if (place.run) {
        place.run();
      } else if (place.href) {
        navigate(place.href);
      }
    }
  };
  return (
    <div className="flex min-h-0 flex-col gap-2">
      <div className="flex items-center gap-2 border-b border-hairline px-2 pb-2">
        <Search aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
        <input
          role="combobox"
          aria-expanded="true"
          aria-controls={listId}
          aria-activedescendant={found[active] ? `${listId}-${active}` : undefined}
          aria-label="Find a page or an action"
          placeholder="Go to or do…"
          value={query}
          onChange={(event) => {
            setQuery(event.target.value);
            setActive(0);
          }}
          onKeyDown={(event) => {
            if (event.key === "ArrowDown") {
              event.preventDefault();
              setActive((index) => Math.min(index + 1, found.length - 1));
            } else if (event.key === "ArrowUp") {
              event.preventDefault();
              setActive((index) => Math.max(index - 1, 0));
            } else if (event.key === "Enter") {
              event.preventDefault();
              go(found[active]);
            }
          }}
          className="min-h-control w-full bg-transparent text-body text-ink outline-none placeholder:text-ink-tertiary"
        />
      </div>
      <div
        id={listId}
        role="listbox"
        aria-label="Pages and actions"
        className="flex min-h-0 flex-col gap-1 overflow-y-auto"
      >
        {found.length === 0 && <p className="px-2 py-4 text-small text-ink-subtle">Nothing called that.</p>}
        {groupsOf(found).map((group) => (
          <div key={group.name} role="group" aria-label={group.name} className="flex flex-col gap-1">
            <span aria-hidden="true" className="px-2 pt-2 pb-1 text-caption font-medium text-ink-subtle">
              {group.name}
            </span>
            {group.places.map(({ place, index }) => {
              const Icon = place.icon;
              return (
                <button
                  key={place.label}
                  type="button"
                  id={`${listId}-${index}`}
                  role="option"
                  aria-selected={index === active}
                  tabIndex={-1}
                  onMouseMove={() => setActive(index)}
                  onClick={() => go(place)}
                  className={cn(
                    "flex min-h-control items-center gap-2 rounded-control px-2 text-start text-button pointer-coarse:min-h-touch",
                    index === active ? "bg-surface-3 text-ink" : "text-ink-muted",
                  )}
                >
                  {Icon ? (
                    <Icon aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
                  ) : (
                    <span aria-hidden="true" className="size-4 shrink-0" />
                  )}
                  <span className="flex-1">{place.label}</span>
                  {index === active && (
                    <CornerDownLeft
                      aria-hidden="true"
                      className="size-4 text-ink-subtle"
                      strokeWidth={1.75}
                    />
                  )}
                </button>
              );
            })}
          </div>
        ))}
      </div>
    </div>
  );
}

/** The found places by their group, each keeping its place in the whole list (what the arrow keys move through). */
function groupsOf(found: Place[]): { name: string; places: { place: Place; index: number }[] }[] {
  const groups: { name: string; places: { place: Place; index: number }[] }[] = [];
  found.forEach((place, index) => {
    const last = groups.at(-1);
    if (last?.name === place.group) {
      last.places.push({ place, index });
    } else {
      groups.push({ name: place.group, places: [{ place, index }] });
    }
  });
  return groups;
}
