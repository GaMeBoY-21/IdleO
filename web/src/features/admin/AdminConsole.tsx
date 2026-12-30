import { useQueryClient } from "@tanstack/react-query";
import "./states";
import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { Toasts } from "@/components/shell/Toasts";
import { Link, Route, Switch, useLocation } from "wouter";
import { LogOut } from "lucide-react";
import { Wordmark } from "@/brand/Wordmark";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { cn } from "@/lib/cn";
import { ADMIN, adminApi, adminSession } from "./api";
import { CONSOLE_SCREENS } from "./console-screens";
import { Gate } from "./Gate";
import { HelpButton, KeysProvider } from "./Keys";
import { forgetRecent, PaletteButton, PaletteProvider } from "./Palette";
import { NeedsPermission, useCan } from "./permissions";
import { useApprovalsWaiting, useQueueCounts } from "./queueCounts";

const ConsoleBell = lazy(() => import("./ConsoleBell").then((module) => ({ default: module.ConsoleBell })));

/** The bell, in a box of its own size until its chunk arrives, so the buttons beside it never move. */
const Bell = () => (
  <div className="size-8 pointer-coarse:size-touch">
    <Suspense fallback={null}>
      <ConsoleBell />
    </Suspense>
  </div>
);

/**
 * The admin console (ADR 0027), on the admin site alone (admin.idleo.in, ADR 0058): a left navigation and dense tables,
 * in the app's the dark theme tokens (and the light theme, with the device). Its frame is one chunk and each screen another
 * (console-screens.ts).
 */
export const ADMIN_SCREENS = [
  { href: "/admin/", label: "Control room", needs: "ops.dashboard.read" },
  { href: "/admin/inbox/", label: "Inbox", needs: "queues.read" },
  { href: "/admin/users/", label: "Users", needs: "users.read" },
  { href: "/admin/hosts/", label: "Hosts", needs: "hosts.read" },
  { href: "/admin/fleet/", label: "Fleet", needs: "fleet.read" },
  { href: "/admin/sessions/", label: "Sessions", needs: "sessions.read" },
  { href: "/admin/review/", label: "Review queue", needs: "review.read" },
  { href: "/admin/disputes/", label: "Reports", needs: "disputes.read" },
  { href: "/admin/message-reports/", label: "Message reports", needs: "messages.read" },
  { href: "/admin/chargebacks/", label: "Chargebacks", needs: "payments.read" },
  { href: "/admin/abuse/", label: "Abuse", needs: "abuse.read" },
  { href: "/admin/appeals/", label: "Appeals", needs: "enforcement.read" },
  { href: "/admin/images/", label: "Images", needs: "images.read" },
  { href: "/admin/tickets/", label: "Tickets", needs: "tickets.read" },
  { href: "/admin/bugs/", label: "Bugs", needs: "bugs.read" },
  { href: "/admin/money/", label: "Money", needs: "money.read" },
  { href: "/admin/ledger/", label: "Ledger", needs: "ledger.read" },
  { href: "/admin/adjustments/", label: "Adjustments", needs: "ledger.read" },
  { href: "/admin/months/", label: "Months", needs: "ledger.read" },
  { href: "/admin/money-reports/", label: "Money reports", needs: "money.read" },
  { href: "/admin/unit-economics/", label: "Unit economics", needs: "money.read" },
  { href: "/admin/settlements/", label: "Settlements", needs: "recon.read" },
  { href: "/admin/payments/", label: "Payments", needs: "payments.read" },
  { href: "/admin/refunds/", label: "Refunds", needs: "refunds.read" },
  { href: "/admin/invoices/", label: "Invoices", needs: "invoices.read" },
  { href: "/admin/payouts/", label: "Payouts", needs: "payouts.read" },
  { href: "/admin/verification/", label: "Verification", needs: "verifications.read" },
  { href: "/admin/clawbacks/", label: "Clawbacks", needs: "clawbacks.read" },
  { href: "/admin/tax/", label: "Tax", needs: "tax.export" },
  { href: "/admin/markets/", label: "Countries", needs: "markets.read" },
  { href: "/admin/sanctions/", label: "Sanctions", needs: "sanctions.read" },
  { href: "/admin/flags/", label: "Flags", needs: "flags.read" },
  { href: "/admin/invites/", label: "Invites", needs: "invites.read" },
  { href: "/admin/number-checks/", label: "Number checks", needs: "users.read" },
  { href: "/admin/notices/", label: "Notices", needs: "notices.publish" },
  { href: "/admin/approvals/", label: "Approvals", needs: "approvals.read" },
  { href: "/admin/audit/", label: "Audit log", needs: "audit.read" },
  { href: "/admin/security/", label: "Your access", needs: "" },
] as const;

/** A screen, once its section's permission is held; it never asks the server for what would be refused. */
function guarded(href: string, screen: React.ReactNode) {
  const needs = ADMIN_SCREENS.find((candidate) => candidate.href === href)?.needs ?? "";
  return <NeedsPermission permission={needs}>{screen}</NeedsPermission>;
}

export function AdminConsole() {
  return (
    <Gate>
      <PaletteProvider screens={ADMIN_SCREENS}>
        <KeysProvider>
          <Layout>
            <Suspense fallback={<Skeleton className="h-16 w-full" />}>
              <Switch>
                {Object.entries(CONSOLE_SCREENS).map(([href, { Screen }]) =>
                  // Your access is everyone's: it's where an admin without a section's permission sees what they have.
                  href === "/admin/security/" ? (
                    <Route key={href} path={href} component={Screen} />
                  ) : (
                    <Route key={href} path={href}>
                      {guarded(href, <Screen />)}
                    </Route>
                  ),
                )}
              </Switch>
            </Suspense>
          </Layout>
        </KeysProvider>
      </PaletteProvider>
    </Gate>
  );
}

/**
 * The sidebar's sections in groups (web/DESIGN.md "The admin sidebar"), in the order an admin's day runs: what needs doing
 * now, the people and their machines, sessions, trust and safety, money, the books, the platform, then their own access.
 * Every screen is in exactly one; a group shows only the screens this admin may open.
 */
const GROUPS: { label: string; hrefs: readonly string[] }[] = [
  { label: "Today", hrefs: ["/admin/", "/admin/inbox/", "/admin/approvals/"] },
  {
    label: "People and hosts",
    hrefs: ["/admin/users/", "/admin/hosts/", "/admin/fleet/", "/admin/invites/", "/admin/number-checks/"],
  },
  { label: "Sessions", hrefs: ["/admin/sessions/", "/admin/review/", "/admin/images/"] },
  {
    label: "Trust and safety",
    hrefs: [
      "/admin/disputes/",
      "/admin/message-reports/",
      "/admin/chargebacks/",
      "/admin/abuse/",
      "/admin/appeals/",
      "/admin/sanctions/",
      "/admin/tickets/",
      "/admin/bugs/",
    ],
  },
  {
    label: "Money",
    hrefs: [
      "/admin/money/",
      "/admin/unit-economics/",
      "/admin/payments/",
      "/admin/refunds/",
      "/admin/invoices/",
      "/admin/payouts/",
      "/admin/verification/",
      "/admin/clawbacks/",
    ],
  },
  {
    label: "Books",
    hrefs: [
      "/admin/ledger/",
      "/admin/adjustments/",
      "/admin/months/",
      "/admin/settlements/",
      "/admin/money-reports/",
      "/admin/tax/",
    ],
  },
  { label: "Platform", hrefs: ["/admin/markets/", "/admin/flags/", "/admin/notices/", "/admin/audit/"] },
  { label: "Settings", hrefs: ["/admin/security/"] },
];

/** A count beside a section: a quiet pill, red when something is past its target. */
const COUNT = "tabular ms-auto rounded-full bg-surface-3 px-2 text-caption text-ink-muted";

/**
 * The console's frame (web/DESIGN.md "Forms"): the app's sidebar, denser: 240 px wide, its
 * sections in eight groups with items 36 px tall from 768 px, and the sidebar itself scrolls when the window is shorter
 * than the list. On a phone it's one bar, the sections (44 px items) behind Menu, so each screen starts with its own content.
 */
function Layout({ children }: { children: React.ReactNode }) {
  const [path] = useLocation();
  const client = useQueryClient();
  const can = useCan();
  const screens = ADMIN_SCREENS.filter((screen) => can(screen.needs));
  // Where this page is, for the top bar's breadcrumbs: its group, then its own name.
  const here = ADMIN_SCREENS.find((screen) => screen.href === path);
  const group = GROUPS.find((candidate) => candidate.hrefs.includes(path));
  // On a phone the sections are behind Menu, so a screen starts with its own content; going anywhere closes it.
  const [menu, setMenu] = useState<string | null>(null);
  const menuOpen = menu === path;
  const waiting = useApprovalsWaiting();
  const counts = useQueueCounts();
  const [icons, setIcons] = useState<typeof import("./navIcons") | null>(null);
  useEffect(() => {
    void import("./navIcons").then(setIcons);
  }, []);
  const leave = async () => {
    await adminApi.DELETE("/admin/v1/session").catch(() => undefined);
    adminSession.clear();
    forgetRecent();
    client.removeQueries({ queryKey: [ADMIN] });
  };
  // The page's own item is in sight in a sidebar shorter than its list.
  const sections = useRef<HTMLElement>(null);
  useEffect(() => {
    sections.current?.querySelector("[aria-current]")?.scrollIntoView({ block: "nearest" });
  }, [path, screens.length]);
  const item = (screen: (typeof ADMIN_SCREENS)[number]) => {
    const current = path === screen.href;
    const Icon = icons ? (icons.ICONS[screen.href] ?? icons.FALLBACK) : null;
    return (
      <li key={screen.href}>
        <Link
          href={screen.href}
          aria-current={current ? "page" : undefined}
          className={cn(
            "flex min-h-touch items-center gap-2 rounded-control px-2 text-small whitespace-nowrap transition-colors duration-press md:min-h-8",
            current
              ? "bg-surface-3 font-medium text-ink"
              : "text-ink-subtle hover:bg-surface-2 hover:text-ink",
          )}
        >
          <span aria-hidden="true" className="flex size-4 shrink-0">
            {Icon && <Icon className="size-4" strokeWidth={current ? 2 : 1.75} />}
          </span>
          <span className="truncate">{screen.label}</span>
          {screen.href === "/admin/inbox/" && counts.data && (
            <span
              className={cn(COUNT, counts.data.breaching > 0 && "bg-danger text-danger-fg")}
              data-testid="inbox-count"
              aria-label={`${counts.data.mine} mine, ${counts.data.unassigned} unassigned, ${counts.data.breaching} breaching`}
            >
              {/* What's this admin's own; red when anything is past its target, with how many in its name. */}
              {counts.data.mine} mine
              {counts.data.breaching > 0 && ` · ${counts.data.breaching} late`}
            </span>
          )}
          {screen.href === "/admin/approvals/" && (waiting.data?.pending ?? 0) > 0 && (
            <span className={COUNT} aria-label={`${waiting.data?.pending ?? 0} waiting`}>
              {waiting.data?.pending}
            </span>
          )}
        </Link>
      </li>
    );
  };
  return (
    <div className="dense flex min-h-dvh flex-col md:flex-row">
      <header className="flex flex-wrap items-center gap-2 border-b border-hairline bg-surface-1 px-4 py-2 md:sticky md:top-0 md:h-dvh md:w-sidebar md:shrink-0 md:flex-col md:flex-nowrap md:items-stretch md:gap-2 md:border-e md:border-b-0 md:p-0">
        <div className="flex basis-full items-center gap-2 md:h-header md:basis-auto md:border-b md:border-hairline md:px-4">
          <Link
            href="/admin/"
            className="flex min-h-touch items-center gap-2 text-ink md:min-h-0"
            aria-label="IdleO admin, control room"
          >
            <Wordmark className="text-section" />
          </Link>
          <span className="rounded-full border border-hairline-strong px-2 text-caption text-ink-subtle">
            Admin
          </span>
          <div className="ms-auto md:hidden">
            <Bell />
          </div>
        </div>
        <div className="flex gap-2 md:px-2 md:[&>button]:w-full">
          <PaletteButton />
        </div>
        <nav
          ref={sections}
          aria-label="Admin"
          data-testid="admin-nav"
          className={cn("md:min-h-0 md:flex-1 md:overflow-y-auto md:px-2 md:pb-4", menuOpen && "basis-full")}
        >
          <Button
            data-testid="menu"
            variant="secondary"
            className="md:hidden"
            aria-expanded={menuOpen}
            aria-controls="admin-sections"
            onClick={() => setMenu(menuOpen ? null : path)}
          >
            Menu
          </Button>
          <div
            id="admin-sections"
            className={cn(menuOpen ? "flex" : "hidden", "flex-col gap-2 pt-4 md:flex md:pt-0")}
          >
            {GROUPS.filter((group) => screens.some((screen) => group.hrefs.includes(screen.href))).map(
              (group) => (
                <div key={group.label} role="group" aria-label={group.label} className="flex flex-col">
                  <h2 className="px-2 pt-4 pb-1 text-caption font-medium text-ink-tertiary">{group.label}</h2>
                  <ul className="flex flex-col gap-px">
                    {screens.filter((screen) => group.hrefs.includes(screen.href)).map(item)}
                  </ul>
                </div>
              ),
            )}
          </div>
        </nav>
        <div className="md:border-t md:border-hairline md:p-2">
          <button
            type="button"
            data-testid="leave-the-console"
            onClick={() => void leave()}
            className="flex min-h-touch w-full items-center gap-2 rounded-control px-2 text-small text-ink-subtle hover:bg-surface-2 hover:text-ink md:min-h-8"
          >
            <LogOut aria-hidden="true" className="size-4" strokeWidth={1.75} />
            Leave the console
          </button>
        </div>
      </header>
      <div className="flex min-w-0 flex-1 flex-col">
        {/* Over the tables' sticky heads, so the bell's panel is too. */}
        <div className="sticky top-0 z-popover hidden h-header items-center justify-between gap-4 border-b border-hairline bg-canvas/80 px-8 backdrop-blur md:flex">
          <p className="truncate text-small text-ink-subtle">
            {group && <span>{group.label}</span>}
            <span className="here">
              {group && <span className="px-2 text-ink-tertiary">/</span>}
              <span className="font-medium text-ink">{here?.label ?? "Control room"}</span>
            </span>
          </p>
          <div className="flex items-center gap-2">
            <HelpButton />
            <Bell />
          </div>
        </div>
        <main className="w-full min-w-0 flex-1 px-4 py-6 md:px-8">{children}</main>
      </div>
      <Toasts />
    </div>
  );
}
