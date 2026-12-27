import { House, Landmark, Laptop, LifeBuoy, MessageSquare, Wallet } from "lucide-react";
import { NextPayoutChip } from "@/features/hosting/NextPayoutChip";
import { MessagesBadge } from "@/features/messages/MessagesBadge";
import { appLink } from "@/lib/site-links";
import { currentByPrefix, type SiteNav } from "../types";
import { HOST_PATHS } from "./paths";

/**
 * The host site's bars (web/DESIGN.md "Navigation"). No renting here (ADR 0058): the renter app is one quiet link in the
 * account menu. A laptop's screens and adding one are flows on a phone, as the session screen is in the renter app.
 */
export const nav: SiteNav = {
  side: "hosting",
  locked: {
    title: "Hosting isn't open for your account yet",
    body: "Hosting needs its own invite code.",
  },
  destinations: [
    { href: HOST_PATHS.home, label: "Home" },
    { href: HOST_PATHS.laptops, label: "Laptops" },
    { href: HOST_PATHS.earnings, label: "Earnings" },
    { href: HOST_PATHS.payouts, label: "Payouts" },
    { href: HOST_PATHS.messages, label: "Messages", badge: MessagesBadge },
    { href: HOST_PATHS.help, label: "Help" },
  ],
  phoneDestinations: [
    { href: HOST_PATHS.home, label: "Home", icon: House },
    { href: HOST_PATHS.laptops, label: "Laptops", icon: Laptop },
    { href: HOST_PATHS.earnings, label: "Earnings", icon: Wallet },
    { href: HOST_PATHS.payouts, label: "Payouts", icon: Landmark },
    { href: HOST_PATHS.help, label: "Help", icon: LifeBuoy },
  ],
  // A laptop's own screens, adding one and the sessions it ran are under Laptops; payout details under Payouts.
  isCurrent: (pathname, href) =>
    href === HOST_PATHS.laptops
      ? [HOST_PATHS.laptops, HOST_PATHS.laptop, HOST_PATHS.add, HOST_PATHS.link, HOST_PATHS.sessions].some(
          (at) => pathname.startsWith(at),
        )
      : href === HOST_PATHS.payouts
        ? pathname.startsWith(HOST_PATHS.payouts) || pathname.startsWith(HOST_PATHS.payoutDetails)
        : currentByPrefix(pathname, href),
  isFlow: (pathname) =>
    pathname.startsWith(HOST_PATHS.laptop) ||
    pathname.startsWith(HOST_PATHS.link) ||
    pathname === HOST_PATHS.add,
  accountSections: [
    { href: "/account/", label: "Profile" },
    { href: "/account/security/", label: "Sign-in & security" },
    {
      href: HOST_PATHS.payoutDetails,
      label: "Payout details",
    },
    {
      href: "/account/data/",
      label: "Your data",
    },
    { href: "/account/help/", label: "Help" },
  ],
  menuItems: [{ href: HOST_PATHS.messages, label: "Messages", icon: MessageSquare }],
  otherSite: { href: appLink("/"), label: "Rent a GPU" },
  chip: NextPayoutChip,
};
