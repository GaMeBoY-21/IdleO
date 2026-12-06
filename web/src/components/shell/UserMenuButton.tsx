import { ChevronsUpDown, Ellipsis } from "lucide-react";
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

/** The avatar: the name's first letter in a small round. */
export function Avatar({ large = false }: { large?: boolean }) {
  const name = useName();
  return (
    <span
      aria-hidden="true"
      className={cn(
        "flex shrink-0 items-center justify-center rounded-full border border-hairline bg-surface-3 font-medium text-ink",
        large ? "size-touch text-body" : "size-6 text-caption",
      )}
    >
      {name.charAt(0).toUpperCase()}
    </span>
  );
}

/**
 * What the menu opens from, drawn the same before and after the menu's code arrives, so nothing moves. In the sidebar:
 * the avatar, the name and a chevron (the avatar alone when collapsed), named by what it shows ("Asha, account and
 * settings") so voice control finds it (WCAG 2.5.3). On a phone: the tab bar's "More".
 */
export const MenuFace = forwardRef<
  HTMLButtonElement,
  ButtonHTMLAttributes<HTMLButtonElement> & { place: MenuPlace; collapsed?: boolean }
>(function MenuFace({ place, collapsed = false, className, ...props }, ref) {
  const name = useName();
  if (place === "tab") {
    return (
      <button
        ref={ref}
        type="button"
        aria-label="More"
        className={cn(
          "flex h-full w-full flex-col items-center justify-center gap-1 text-ink-subtle data-[state=open]:text-ink",
          className,
        )}
        {...props}
      >
        <Ellipsis aria-hidden="true" className="size-5" strokeWidth={1.75} />
        <span className="text-caption">More</span>
      </button>
    );
  }
  return (
    <button
      ref={ref}
      type="button"
      title={name}
      className={cn(
        "flex min-h-control w-full min-w-0 items-center gap-2 rounded-control px-2 text-button text-ink-muted transition-colors duration-press hover:bg-surface-2 hover:text-ink data-[state=open]:bg-surface-3 data-[state=open]:text-ink",
        collapsed && "justify-center",
        className,
      )}
      {...props}
    >
      <Avatar />
      {/* Named by what it shows, then what it opens ("Asha, account and settings"), so voice control finds it. */}
      {collapsed ? (
        <span className="sr-only">{name}, account and settings</span>
      ) : (
        <>
          <span aria-hidden="true" className="min-w-0 flex-1 truncate text-left">
            {name}
          </span>
          <span className="sr-only">{name}, account and settings</span>
          <ChevronsUpDown aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
        </>
      )}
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
