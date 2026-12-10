import { lazy, Suspense, useState } from "react";
import { useNotifications, useSignOutEverywhere } from "@/api/account";
import { useCachedMe, useMeAfterPaint } from "@/api/queries";
import { SectionHeader } from "@/components/ui/Headers";
import { signOut } from "@/auth";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { AppearanceChoice } from "@/components/shell/AppearanceChoice";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";
import { passkeysAvailable } from "@/lib/webauthn";
import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
import { nav } from "@site/site";
import { NameRow, ROW } from "./NameRow";
import { NotificationChoices } from "./NotificationChoices";
import { RegionRow } from "./RegionRow";
import { ChangeThemElsewhere, EDITS, PasskeysIntro } from "./WaysInParts";

const METHODS: Record<string, string> = {
  google: "Google",
  "email-link": "An email link",
  phone: "A phone code",
};

// Adding and removing ways in, and passkeys (ADR 0068), load once the screen has painted.
const WaysIn = lazy(() => import("./WaysIn").then((module) => ({ default: module.WaysIn })));

// The sheet (Radix) isn't needed until Sign out everywhere is pressed: loaded with the screen, it would count against
// its speed budget (ADR 0018).
const SignOutEverywhereDialog = lazy(() =>
  import("./SignOutEverywhereDialog").then((module) => ({ default: module.SignOutEverywhereDialog })),
);

/**
 * The account: who you are, how you sign in, and what you're told about (ADR 0024). The notification choices come
 * last on purpose, so their loading skeleton, whatever height their rows turn out, moves nothing below it.
 */
export function Account() {
  useTitle("Account");
  // The account and the choices aren't what the screen paints first (what's kept of the account draws its rows, and the rest
  // fills them), so they're asked for once it has painted: a request made before the first paint counts against the speed
  // budgets (ADR 0018).
  const me = useMeAfterPaint();
  const kept = useCachedMe();
  const painted = useAfterPaint();
  const notifications = useNotifications(painted);
  const since = staleSince(me, notifications);
  const methods = me.data?.signInMethods.map((method) => METHODS[method] ?? method).join(", ") ?? "";
  const [ending, setEnding] = useState(false);
  const everywhere = useSignOutEverywhere();

  return (
    <AccountFrame title="Account">
      {since !== null && <StaleNotice updatedAt={since} />}
      <div className="flex min-w-0 flex-col gap-10">
        <section aria-labelledby="you-title" className="flex flex-col">
          <SectionHeader id="you-title">
            <span className="md:hidden">You</span>
            <span className="hidden md:inline">Profile</span>
          </SectionHeader>
          {me.data || (kept && !me.isError) ? (
            <div className="flex flex-col divide-y divide-hairline border-t border-hairline">
              <NameRow
                name={
                  me.data
                    ? (me.data.displayName ?? me.data.email ?? "You")
                    : (kept?.displayName ?? kept?.emailName ?? "You")
                }
              />
              <RegionRow region={me.data?.region ?? kept?.region} />
              {(!me.data || methods !== "") && (
                <Fact label="Signed in with" value={me.data ? methods : undefined} />
              )}
              {nav.accountSections.flatMap(({ href, label, detail }) =>
                detail
                  ? [
                      <Link key={href} href={href} className={`${ROW} hover:bg-surface-2 md:hidden`}>
                        <div className="flex min-w-0 flex-1 flex-col gap-1">
                          <p className="text-card font-semibold">{label}</p>
                          <p className="text-small text-ink-subtle">{detail}</p>
                        </div>
                        <ChevronRight
                          aria-hidden="true"
                          className="size-5 shrink-0 text-ink-subtle"
                          strokeWidth={1.75}
                        />
                      </Link>,
                    ]
                  : [],
              )}
            </div>
          ) : me.isError ? (
            <ErrorState
              error={me.error}
              what="your account"
              onRetry={() => void me.refetch()}
              retrying={me.isFetching}
            />
          ) : (
            <div
              className="flex flex-col divide-y divide-hairline"
              role="status"
              aria-label="Loading your account"
            >
              {[0, 1, 2].map((key) => (
                <div key={key} className={ROW}>
                  <div className="flex flex-1 flex-col gap-1">
                    <SkeletonLine size="caption" width="w-16" />
                    <SkeletonLine size="card" width="w-1/2" />
                  </div>
                  {key === 0 && <Skeleton className="h-control pointer-coarse:h-touch w-16" />}
                </div>
              ))}
            </div>
          )}
        </section>
        <section aria-labelledby="security-title" className="flex flex-col">
          <SectionHeader id="security-title">Signing in</SectionHeader>
          {me.data && painted ? (
            <Suspense fallback={<WaysInSkeleton />}>
              <WaysIn me={me.data} />
            </Suspense>
          ) : me.isError ? null : (
            <WaysInSkeleton />
          )}
          <div className={`${ROW} border-t border-hairline`}>
            <div className="flex min-w-0 flex-1 flex-col gap-1">
              <p className="text-button text-ink">Sign out everywhere</p>
              <p className="max-w-prose text-small text-ink-muted">
                Signed in somewhere you&rsquo;re not? This signs out every browser and phone at once, this one
                too.
              </p>
            </div>
            <Button variant="danger" className="shrink-0" onClick={() => setEnding(true)}>
              Sign out everywhere
            </Button>
          </div>
          <div className="pt-4 md:hidden">
            <Button variant="ghost" onClick={() => void signOut()}>
              Sign out
            </Button>
          </div>
        </section>
        <AppearanceChoice />
        <section aria-labelledby="notifications-title" className="flex flex-col gap-2">
          <SectionHeader
            id="notifications-title"
            description="Choose what we tell you about, by email and in the app."
          >
            Notifications
          </SectionHeader>
          {notifications.data ? (
            notifications.data.items.length === 0 ? (
              <EmptyState title="Nothing to choose yet">
                The messages we send will be listed here, each with a switch.
              </EmptyState>
            ) : (
              <NotificationChoices items={notifications.data.items} />
            )
          ) : notifications.isError ? (
            <ErrorState
              error={notifications.error}
              what="your notification choices"
              onRetry={() => void notifications.refetch()}
              retrying={notifications.isFetching}
            />
          ) : (
            <div
              className="flex flex-col divide-y divide-hairline"
              role="status"
              aria-label="Loading your notification choices"
            >
              {[0, 1, 2, 3, 4].map((key) => (
                <div key={key} className={ROW}>
                  <div className="flex flex-1 flex-col gap-1">
                    <SkeletonLine size="card" width="w-2/3" />
                  </div>
                  <Skeleton className="h-7 w-12" />
                  <Skeleton className="h-7 w-12" />
                </div>
              ))}
            </div>
          )}
        </section>
      </div>
      {ending && (
        <Suspense fallback={null}>
          <SignOutEverywhereDialog
            open
            busy={everywhere.isPending}
            error={
              everywhere.isError ? <Banner tone="danger">{problemMessage(everywhere.error)}</Banner> : null
            }
            onOpenChange={(open) => {
              if (!open) {
                setEnding(false);
                everywhere.reset();
              }
            }}
            onConfirm={() => everywhere.mutate(undefined, { onSuccess: () => void signOut() })}
          />
        </Suspense>
      )}
    </AccountFrame>
  );
}

/**
 * Signing in while WaysIn loads, drawn as WaysIn draws it for most accounts: its three rows, then its passkeys with
 * none yet and the form to add one. Each line is its text's own height and the words are WaysIn's, so nothing below
 * moves when it arrives.
 */
function WaysInSkeleton() {
  return (
    <div className="flex flex-col">
      <div
        className="flex flex-col divide-y divide-hairline border-t border-hairline"
        role="status"
        aria-label="Loading how you sign in"
      >
        {[0, 1, 2].map((key) => (
          <div key={key} className={ROW}>
            <div className="flex flex-1 flex-col gap-1">
              <SkeletonLine size="button" width="w-24" />
              <SkeletonLine size="small" width="w-1/2" />
            </div>
            {EDITS && <Skeleton className="h-control pointer-coarse:h-touch w-16" />}
          </div>
        ))}
      </div>
      {!EDITS && <ChangeThemElsewhere />}
      <div className="flex flex-col gap-2 border-t border-hairline pt-4">
        <PasskeysIntro />
        <SkeletonLine size="small" width="w-1/2" />
        {passkeysAvailable() ? (
          // The name field, with the line under it kept for its message, and Add a passkey: beside it from md.
          <div className="flex flex-col gap-2 md:flex-row md:items-start">
            <div className="flex flex-col gap-2 md:flex-1">
              <Skeleton className="h-control pointer-coarse:h-touch" />
              <div className="h-4.5" />
            </div>
            <Skeleton className="h-control pointer-coarse:h-touch w-32" />
          </div>
        ) : (
          <SkeletonLine size="small" width="w-1/2" />
        )}
      </div>
    </div>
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
        <p className="text-small font-medium text-ink-subtle">{label}</p>
        {value === undefined ? (
          <SkeletonLine size="card" width="w-1/2" />
        ) : (
          // Never cut short: a long email wraps (web/DESIGN.md "Type").
          <p className="text-body break-all text-ink">{value}</p>
        )}
        {note !== undefined && <p className="text-small text-danger">{note}</p>}
      </div>
      {action}
    </div>
  );
}
