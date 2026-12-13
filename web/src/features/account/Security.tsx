import { useMeAfterPaint } from "@/api/queries";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { ROW } from "./NameRow";
import { SettingsCard } from "./SettingsCard";
import { WaysIn } from "./WaysIn";
import { ChangeThemElsewhere, EDITS } from "./WaysInParts";

/**
 * Account's Sign-in & security (web/DESIGN.md "Account", ADR 0068): every way into the account, the one this session
 * used marked, with Add, Change and Remove on the renter app; then the passkeys that prove it's you when something asks
 * for a fresh sign-in. Signing out everywhere is the danger zone's, on Profile.
 */
export function Security() {
  const me = useMeAfterPaint();
  const since = staleSince(me);
  return (
    <AccountFrame title="Sign-in & security" trail={[{ href: "/account/", label: "Account" }]}>
      {since !== null && <StaleNotice updatedAt={since} />}
      {me.data ? (
        <WaysIn me={me.data} />
      ) : me.isError ? (
        <ErrorState
          error={me.error}
          what="how you sign in"
          onRetry={() => void me.refetch()}
          retrying={me.isFetching}
        />
      ) : (
        <SecuritySkeleton />
      )}
    </AccountFrame>
  );
}

/** The two cards as WaysIn draws them for most accounts: three ways in, then no passkeys yet. */
function SecuritySkeleton() {
  return (
    <>
      <SettingsCard id="ways-title" title="Ways to sign in">
        <div
          className="flex flex-col divide-y divide-hairline"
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
      </SettingsCard>
      <SettingsCard id="passkeys-title" title="Passkeys">
        <div className={ROW}>
          <SkeletonLine size="small" width="w-1/2" />
        </div>
      </SettingsCard>
    </>
  );
}
