import { ArrowUpRight, Bug, LogOut, Monitor, Moon, Sun, User } from "lucide-react";
import { DropdownMenu } from "radix-ui";
import { useState } from "react";
import { Link } from "wouter";
import { signOut, useAuth } from "@/auth";
import { config } from "@/config";
import { applyThemeChoice, readThemeChoice, type ThemeChoice } from "@/design/theme";
import { cn } from "@/lib/cn";
import { nav } from "@site/site";
import { MenuFace, type MenuPlace } from "./UserMenuButton";

const item =
  "flex min-h-control cursor-default items-center gap-2 rounded-control px-2 text-button outline-none select-none data-highlighted:bg-surface-3 pointer-coarse:min-h-touch";

const THEMES: { value: ThemeChoice; label: string; icon: typeof Sun }[] = [
  { value: "system", label: "Match my device", icon: Monitor },
  { value: "light", label: "Light", icon: Sun },
  { value: "dark", label: "Dark", icon: Moon },
];

/**
 * The account's menu (web/DESIGN.md "Navigation"): who's signed in, Account, the site's own items, Appearance, the one
 * quiet link to the other site (ADR 0058) and signing out. It opens from the sidebar's foot (`sidebar`), and on a phone
 * from the tab bar's "More" (`tab`).
 */
export function UserMenu({
  defaultOpen = false,
  place = "sidebar",
  collapsed = false,
}: {
  defaultOpen?: boolean;
  place?: MenuPlace;
  collapsed?: boolean;
}) {
  const auth = useAuth();
  const email = auth.status === "signed-in" ? auth.user.email : null;
  const [theme, setTheme] = useState<ThemeChoice>(readThemeChoice);

  return (
    <DropdownMenu.Root modal={false} defaultOpen={defaultOpen}>
      <DropdownMenu.Trigger asChild>
        <MenuFace place={place} collapsed={collapsed} />
      </DropdownMenu.Trigger>
      <DropdownMenu.Portal>
        <DropdownMenu.Content
          align={place === "sidebar" ? "start" : "end"}
          side="top"
          sideOffset={place === "tab" ? 12 : 8}
          className="appear z-popover w-menu rounded-card border border-hairline-strong bg-surface-2 p-1 shadow-menu"
        >
          {email && (
            <DropdownMenu.Label className="break-all px-2 py-2 text-caption text-ink-subtle">
              Signed in as {email}
            </DropdownMenu.Label>
          )}
          <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
          <DropdownMenu.Item asChild className={item}>
            <Link href="/account/">
              <User aria-hidden="true" className="size-4" strokeWidth={1.75} />
              Account
            </Link>
          </DropdownMenu.Item>
          {nav.menuItems
            // One the sidebar has too is here only on a phone, where there's no sidebar.
            .filter(
              (menuItem) => place === "tab" || !nav.destinations.some(({ href }) => href === menuItem.href),
            )
            .map(({ href, label, icon: Icon }) => (
              <DropdownMenu.Item key={href} asChild className={item}>
                <Link href={href}>
                  <Icon aria-hidden="true" className="size-4" strokeWidth={1.75} />
                  {label}
                </Link>
              </DropdownMenu.Item>
            ))}
          <DropdownMenu.Item asChild className={item}>
            <Link href={`/account/help/?bug=${location.pathname}`}>
              <Bug aria-hidden="true" className="size-4" strokeWidth={1.75} />
              Report a bug
            </Link>
          </DropdownMenu.Item>
          <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
          <DropdownMenu.Label className="px-2 pt-1 pb-1 text-caption font-medium text-ink-subtle">
            Appearance
          </DropdownMenu.Label>
          <DropdownMenu.RadioGroup
            value={theme}
            onValueChange={(value) => {
              const choice = value as ThemeChoice;
              setTheme(choice);
              applyThemeChoice(choice, config.siteUrl);
            }}
          >
            {THEMES.map(({ value, label, icon: Icon }) => (
              <DropdownMenu.RadioItem
                key={value}
                value={value}
                onSelect={(event) => event.preventDefault()}
                className={cn(item, "text-ink-subtle data-[state=checked]:text-ink")}
              >
                <Icon aria-hidden="true" className="size-4" strokeWidth={1.75} />
                <span className="flex-1">{label}</span>
                <DropdownMenu.ItemIndicator className="size-1.5 rounded-full bg-ink" />
              </DropdownMenu.RadioItem>
            ))}
          </DropdownMenu.RadioGroup>
          <DropdownMenu.Separator className="my-1 h-px bg-hairline" />
          <DropdownMenu.Item asChild className={cn(item, "text-ink-subtle")}>
            <a href={nav.otherSite.href}>
              <ArrowUpRight aria-hidden="true" className="size-4" strokeWidth={1.75} />
              {nav.otherSite.label}
            </a>
          </DropdownMenu.Item>
          <DropdownMenu.Item className={item} data-testid="sign-out" onSelect={() => void signOut()}>
            <LogOut aria-hidden="true" className="size-4" strokeWidth={1.75} />
            Sign out
          </DropdownMenu.Item>
        </DropdownMenu.Content>
      </DropdownMenu.Portal>
    </DropdownMenu.Root>
  );
}
