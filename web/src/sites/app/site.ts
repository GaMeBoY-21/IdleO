import { Activity, FolderOpen, House, MessageSquare, Wallet, Zap } from "lucide-react";
import { CreditChip } from "@/features/credit/CreditChip";
import { MessagesBadge } from "@/features/messages/MessagesBadge";
import { hostLink } from "@/lib/site-links";
import { currentByPrefix, type SiteNav } from "../types";

/**
 * The renter app's bars (web/DESIGN.md "Navigation"): the sidebar from 768 px lists all five, and the phone's tab bar the
 * same five with "More" for the rest (Account, signing out). No hosting here (ADR 0058): the host site is one quiet link
 * in the account menu.
 */
export const nav: SiteNav = {
  side: "renting",
  locked: {
    title: "Renting isn't open for your account yet",
    body: "Renting needs its own invite code.",
  },
  destinations: [
    { href: "/", label: "Home" },
    { href: "/browse/", label: "GPUs" },
    { href: "/sessions/", label: "Sessions" },
    { href: "/files/", label: "My files" },
    { href: "/credit/", label: "Credit" },
    { href: "/messages/", label: "Messages", badge: MessagesBadge },
  ],
  phoneDestinations: [
    { href: "/", label: "Home", icon: House },
    { href: "/browse/", label: "GPUs", icon: Zap },
    { href: "/sessions/", label: "Sessions", icon: Activity },
    { href: "/files/", label: "Files", icon: FolderOpen },
    { href: "/credit/", label: "Credit", icon: Wallet },
  ],
  isCurrent: (pathname, href) =>
    href === "/sessions/"
      ? pathname.startsWith("/session")
      : href === "/browse/" && pathname.startsWith("/start")
        ? true
        : currentByPrefix(pathname, href),
  isFlow: (pathname) => pathname.startsWith("/start") || pathname === "/session/",
  accountSections: [
    { href: "/account/", label: "Profile" },
    { href: "/account/security/", label: "Sign-in & security" },
    { href: "/account/billing/", label: "Billing" },
    { href: "/account/keys/", label: "API keys" },
    { href: "/account/secrets/", label: "Secrets" },
    { href: "/account/data/", label: "Your data" },
    { href: "/account/images/", label: "My images" },
    { href: "/account/reports/", label: "Reports" },
    { href: "/account/help/", label: "Help" },
  ],
  menuItems: [{ href: "/messages/", label: "Messages", icon: MessageSquare }],
  otherSite: { href: hostLink("/"), label: "Earn with your laptop" },
  chip: CreditChip,
};
