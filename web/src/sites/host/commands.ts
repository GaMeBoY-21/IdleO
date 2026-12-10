import type { Command } from "@/components/shell/CommandPalette";
import { HOST_PATHS } from "./paths";

/** What the host site's command palette can do besides going to a page (components/shell/CommandPalette.tsx). */
export const commands: Command[] = [
  { label: "Add a laptop", href: HOST_PATHS.add },
  { label: "Change payout details", href: HOST_PATHS.payoutDetails },
  { label: "Write to us", href: "/account/help/" },
];
