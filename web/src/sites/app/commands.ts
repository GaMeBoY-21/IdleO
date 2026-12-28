import type { Command } from "@/components/shell/CommandPalette";

/** What the renter app's command palette can do besides going to a page (components/shell/CommandPalette.tsx). */
export const commands: Command[] = [
  { label: "Add credit", href: "/credit/", needs: "top-ups" },
  { label: "Create an API key", href: "/account/keys/" },
  { label: "Save a secret for a job", href: "/account/secrets/" },
  { label: "Write to us", href: "/account/help/" },
];
