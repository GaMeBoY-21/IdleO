import { lazy, Suspense, useState } from "react";
import { ChevronRight } from "lucide-react";
import { Link, useLocation } from "wouter";
import { useNotifications, useSignOutEverywhere } from "@/api/account";
import { keptMe } from "@/api/kept-me";
import { useCachedMe, useMeAfterPaint } from "@/api/queries";
import { signOut } from "@/auth";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { AppearanceChoice } from "@/components/shell/AppearanceChoice";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { nav } from "@site/site";
import { NameRow, ROW } from "./NameRow";
import { NotificationChoices } from "./NotificationChoices";
import { RegionRow } from "./RegionRow";
import { SettingsSection } from "./SettingsSection";
import { UsernameRow } from "@/features/username/UsernameRow";

// The sheets (Radix) aren't needed until a danger zone button is pressed: loaded with the screen, they would count against
// its speed budget (ADR 0018).
const SignOutEverywhereDialog = lazy(() =>
  import("./SignOutEverywhereDialog").then((module) => ({ default: module.SignOutEverywhereDialog })),
);
const ConfirmDialog = lazy(() =>
  import("@/components/ui/Sheet").then((module) => ({ default: module.ConfirmDialog })),
);

// In the Messages part of the app, not this one.
const MessageSettings = lazy(() => import("@/features/messages/MessageSettings"));

/** A danger zone row's button: danger text in a danger outline, quiet until it's pressed. */
const DANGER = "shrink-0 border border-danger";

/**
 * Account's Profile (web/DESIGN.md "Settings", ADR 0024): who you are, where and how the app reads, what you're told about,
 * and at the foot the danger zone. Each section is a card of rows, each row's one quiet button at its end. The
 * notification choices come after the profile on purpose, so their skeleton, whatever height their rows turn out, moves
 * nothing above it.
 */
export function Account() {
  // The account and the choices aren't what the screen paints first (what's kept of the account draws its rows, and the rest
  // fills them), so they're asked for once it has painted: a request made before the first paint counts against the speed
  // budgets (ADR 0018).
  const me = useMeAfterPaint();
  const kept = useCachedMe();
  // The same words before and after the account arrives, so the name's row never changes height: with no name given, the
  // part of the email before the @, as the frame shows. The whole address is under Sign-in & security.
  const known = me.data ? keptMe(me.data) : kept;
  const painted = useAfterPaint();
  const notifications = useNotifications(painted);
  const since = staleSince(me, notifications);
  const [asking, setAsking] = useState<"everywhere" | "delete" | null>(null);
  const everywhere = useSignOutEverywhere();
  const [, navigate] = useLocation();

  return (
    <AccountFrame title="Profile">
      {since !== null && <StaleNotice updatedAt={since} />}
      <SettingsSection id="you-title" title="Your details">
        {me.data || (kept && !me.isError) ? (
          <>
            <NameRow name={known?.displayName ?? known?.emailName ?? "You"} />
            <UsernameRow
              username={me.data ? (me.data.username ?? null) : undefined}
              changeableFrom={me.data?.usernameChangeableFrom}
            />
            <RegionRow region={me.data?.region ?? kept?.region} />
            <AppearanceChoice />
          </>
        ) : me.isError ? (
          <div className="py-4">
            <ErrorState
              error={me.error}
              what="your account"
              onRetry={() => void me.refetch()}
              retrying={me.isFetching}
            />
          </div>
        ) : (
          <div
            className="flex flex-col divide-y divide-hairline"
            role="status"
            aria-label="Loading your account"
          >
            {[0, 1, 2].map((key) => (
              <div key={key} className={ROW}>
                <div className="setting-text">
                  <SkeletonLine size="caption" width="w-16" />
                  <SkeletonLine size="card" width="w-1/2" />
                </div>
                <Skeleton className="h-control pointer-coarse:h-touch w-16" />
              </div>
            ))}
          </div>
        )}
      </SettingsSection>
      {/* On a phone, the other sections are rows here; from 768 px they are the list beside the page. */}
      <nav aria-label="Account" className="flex flex-col divide-y divide-hairline md:hidden">
        {nav.accountSections
          .filter(({ href }) => href !== "/account/")
          .map(({ href, label }) => (
            <Link key={href} href={href} className={`${ROW} hover:bg-surface-2`}>
              <p className="min-w-0 flex-1 text-card font-semibold">{label}</p>
              <ChevronRight
                aria-hidden="true"
                className="size-5 shrink-0 text-ink-subtle"
                strokeWidth={1.75}
              />
            </Link>
          ))}
      </nav>
      <SettingsSection
        id="notifications-title"
        title="Notifications"
        description="Locked ones are about your money or your safety, so they always stay on."
        rows={false}
      >
        {notifications.data ? (
          notifications.data.items.length === 0 ? (
            <div className="py-4">
              <EmptyState title="Nothing to choose yet">
                The messages we send will be listed here, each with a switch.
              </EmptyState>
            </div>
          ) : (
            <NotificationChoices items={notifications.data.items} />
          )
        ) : notifications.isError ? (
          <div className="py-4">
            <ErrorState
              error={notifications.error}
              what="your notification choices"
              onRetry={() => void notifications.refetch()}
              retrying={notifications.isFetching}
            />
          </div>
        ) : (
          <div
            className="flex flex-col divide-y divide-hairline"
            role="status"
            aria-label="Loading your notification choices"
          >
            {/* As many rows as push the danger zone under the fold, as the loaded table does, so it never moves in view. */}
            {Array.from({ length: 12 }, (_, key) => (
              <div key={key} className={ROW}>
                <div className="setting-text">
                  <SkeletonLine size="card" width="w-2/3" />
                </div>
                <Skeleton className="h-7 w-12" />
                <Skeleton className="h-7 w-12" />
              </div>
            ))}
          </div>
        )}
      </SettingsSection>
      {/* Drawn once the choices above it have their height: added at the page's foot, it never moves anything, and
          nothing moves it. */}
      {(notifications.data || notifications.isError) && (
        <Suspense fallback={null}>
          <MessageSettings />
          <SettingsSection id="danger-title" title="Danger zone" danger>
            <div className={ROW}>
              <div className="flex min-w-0 flex-1 flex-col">
                <p className="text-button text-ink">Sign out everywhere</p>
                <p className="text-small text-ink-muted">Every browser and phone, this one too.</p>
              </div>
              <Button variant="danger" className={DANGER} onClick={() => setAsking("everywhere")}>
                Sign out everywhere
              </Button>
            </div>
            <div className={ROW}>
              <div className="flex min-w-0 flex-1 flex-col">
                <p className="text-button text-ink">Delete account</p>
                <p className="text-small text-ink-muted">
                  Your profile, files and keys, after a wait you can cancel.
                </p>
              </div>
              <Button variant="danger" className={DANGER} onClick={() => setAsking("delete")}>
                Delete account
              </Button>
            </div>
            <div className="py-4 md:hidden">
              <Button variant="secondary" data-testid="sign-out" onClick={() => void signOut()}>
                Sign out
              </Button>
            </div>
          </SettingsSection>
        </Suspense>
      )}
      {asking === "everywhere" && (
        <Suspense fallback={null}>
          <SignOutEverywhereDialog
            open
            busy={everywhere.isPending}
            error={
              everywhere.isError ? <Banner tone="danger">{problemMessage(everywhere.error)}</Banner> : null
            }
            onOpenChange={(open) => {
              if (!open) {
                setAsking(null);
                everywhere.reset();
              }
            }}
            onConfirm={() => everywhere.mutate(undefined, { onSuccess: () => void signOut() })}
          />
        </Suspense>
      )}
      {asking === "delete" && (
        <Suspense fallback={null}>
          <ConfirmDialog
            open
            onOpenChange={(open) => !open && setAsking(null)}
            title="Delete your account?"
            description="The next page says what's deleted, what we must keep and for how long, and the wait before it happens. Nothing is deleted until you confirm there and from the email we send."
            keep="Keep my account"
            confirm="Continue"
            onConfirm={() => navigate("/account/delete/")}
            busy={false}
          />
        </Suspense>
      )}
    </AccountFrame>
  );
}

/** What Account says once mail to the person's address hard-bounced (ADR 0036); it goes when the address changes. */
export { UNDELIVERABLE } from "./words";

const STACKED_ROW = "flex min-h-16 flex-col items-start gap-2 py-4 md:flex-row md:items-center md:gap-4";

export function Fact({
  label,
  value,
  note,
  action,
}: {
  label: string;
  /** Undefined while it's on its way: the row keeps its height. */
  value: string | undefined;
  note?: string | undefined;
  action?: React.ReactNode;
}) {
  return (
    // With an action, a phone puts it under the value, so an email has the row's whole width and its line count
    // doesn't wait on the action's (CLS 0).
    <div className={action ? STACKED_ROW : ROW}>
      <div className="flex min-w-0 flex-1 flex-col gap-1 self-stretch md:self-auto">
        <p className="setting-label">{label}</p>
        {value === undefined ? (
          <SkeletonLine size="card" width="w-1/2" />
        ) : (
          // Never cut short: a long email wraps (web/DESIGN.md "Typography").
          <p className="text-body break-all text-ink">{value}</p>
        )}
        {note !== undefined && <p className="text-small text-danger">{note}</p>}
      </div>
      {action}
    </div>
  );
}
