import { Ellipsis } from "lucide-react";
import { forwardRef, lazy, Suspense, useEffect, useState, type ButtonHTMLAttributes } from "react";
import { useCachedMe } from "@/api/queries";
import { useAuth } from "@/auth";
import { cn } from "@/lib/cn";
import { afterFirstScreen } from "@/lib/after-first-screen";

/** Where the account's menu opens from: the sidebar's foot, or the phone's "More" tab. */
export type MenuPlace = "sidebar" | "tab";

/** The person's name as the app already knows it (the account's, or the start of the email), and its first letter. */
function useName(): string {
  const auth = useAuth();
  const me = useCachedMe();
  const emailName = auth.status === "signed-in" ? auth.user.email?.split("@")[0] : me?.emailName;
  return me?.displayName ?? emailName ?? "Account";
}

/**
 * What the menu opens from, drawn the same before and after the menu's code arrives, so nothing moves. In the sidebar:
 * the name's first letter in a small round and the name (the round alone when collapsed), named by what it shows ("Asha,
 * account and settings") so voice control finds it (WCAG 2.5.3). On a phone: the tab bar's "More".
 */
export const MenuFace = forwardRef<
  HTMLButtonElement,
  ButtonHTMLAttributes<HTMLButtonElement> & { place: MenuPlace; collapsed?: boolean }
>(function MenuFace({ place, collapsed = false, className, ...props }, ref) {
  const name = useName();
  const tab = place === "tab";
  return (
    <button
      ref={ref}
      type="button"
      data-testid="account-menu"
      title={tab ? undefined : name}
      className={cn(
        tab
          ? "flex h-full w-full flex-col items-center justify-center gap-1 text-caption text-ink-subtle"
          : "flex min-h-control w-full min-w-0 items-center gap-2 rounded-control px-2 text-button text-ink-muted transition-colors duration-press hover:bg-surface-2 hover:text-ink data-[state=open]:bg-surface-3",
        "data-[state=open]:text-ink",
        collapsed && "justify-center",
        className,
      )}
      {...props}
    >
      {tab ? (
        <Ellipsis aria-hidden="true" className="size-5" strokeWidth={1.75} />
      ) : (
        <span
          aria-hidden="true"
          className="flex size-6 shrink-0 items-center justify-center rounded-full border border-hairline bg-surface-3 text-caption font-medium text-ink"
        >
          {name.charAt(0).toUpperCase()}
        </span>
      )}
      {!tab && !collapsed && (
        <span aria-hidden="true" className="min-w-0 flex-1 truncate text-start">
          {name}
        </span>
      )}
      <span className={tab ? undefined : "sr-only"}>{tab ? "More" : `${name}, account and settings`}</span>
    </button>
  );
});

const loadMenu = () => import("./UserMenu");
const UserMenu = lazy(() => loadMenu().then((module) => ({ default: module.UserMenu })));

/**
 * The account's menu (Radix's dropdown and its positioning) isn't in the first load, and isn't fetched while the screen
 * is still loading (ADR 0018): it loads once the first screen has, or at once if the person reaches for it first. Until
 * then this is a real button with the same look, which opens the menu when it arrives.
 */
export function UserMenuButton({
  place = "sidebar",
  collapsed = false,
}: {
  place?: MenuPlace;
  collapsed?: boolean;
}) {
  const [wanted, setWanted] = useState<"idle" | "open" | null>(null);

  useEffect(() => afterFirstScreen(() => setWanted((current) => current ?? "idle")), []);

  const placeholder = (
    <MenuFace
      place={place}
      collapsed={collapsed}
      aria-haspopup="menu"
      onPointerEnter={() => void loadMenu()}
      onFocus={() => void loadMenu()}
      onClick={() => setWanted("open")}
    />
  );
  if (wanted === null) {
    return placeholder;
  }
  return (
    <Suspense fallback={placeholder}>
      <UserMenu defaultOpen={wanted === "open"} place={place} collapsed={collapsed} />
    </Suspense>
  );
}
