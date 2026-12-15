import { count } from "@/lib/format";
import { useLocation } from "wouter";
import { SectionHeader } from "@/components/ui/Headers";
import { useCancelDeletion, useDeletion, useRequestDeletion, type DeletionStanding } from "@/api/privacy";
import { signOut } from "@/auth";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { Tile } from "@/components/ui/Tile";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { hostLink } from "@/lib/site-links";
import { HOST_PATHS } from "@/sites/host/paths";

/** What erasure deletes, in the person's words (ADR 0037, docs/reference/personal-data-map.md). */
export const ERASED = [
  "Your profile: your name, your email and how you sign in, here and at the sign-in provider",
  "Your files, your sessions' outputs, checkpoints and logs",
  "Your laptops, removed as Remove does, with their names",
  "Your API keys and device sign-ins",
  "Your messages and what you chose to be told",
  "Your words in reports and ratings",
];

/** "8 years" or "365 days": a period the server gave in days. */
export function period(days: number): string {
  if (days >= 730 && days % 365 <= 2) {
    return `${Math.round(days / 365.25)} years`;
  }
  return count(days, "day");
}

/** What erasure keeps, and for how long, from the periods the server is configured with. */
export function kept(standing: DeletionStanding): string[] {
  return [
    `Money records (your credit's lines, charges and earnings) for ${period(standing.keptFor.moneyRecordsDays)}, under a number that no longer leads to you`,
    `The security log of sign-ins to your account, for ${period(standing.keptFor.securityLogDays)}`,
    "The stars of ratings you gave, without your name",
    `Our backups, which still hold your account for up to ${period(standing.keptFor.backupsDays)}`,
  ];
}

const LINE = "flex min-h-6 items-start gap-2 text-small";

/** The room "We must keep" takes, loading or loaded, at each width: its four lines, wrapped. */
const KEPT_ROOM = "min-h-kept xl:min-h-kept-wide";

/**
 * Account → Delete my account (ADR 0037): what stops it now, what's erased and what we must keep, the free credit given
 * up, and the wait. Asking needs a sign-in in the last 10 minutes; a link in the email confirms it, and the wait can be
 * cancelled here or from the email until the day.
 */
export function DeleteAccount() {
  useTitle("Delete my account");
  const painted = useAfterPaint();
  const standing = useDeletion(painted);
  const since = staleSince(standing);

  return (
    <AccountFrame
      trail={[
        { label: "Account", href: "/account/" },
        { label: "Your data", href: "/account/data/" },
      ]}
      title="Delete my account"
      className="xl:grid xl:grid-cols-5 xl:items-start"
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      <Tile
        as="section"
        aria-labelledby="what-title"
        className="flex flex-col gap-2 md:p-6 xl:col-span-3 xl:p-6"
      >
        <SectionHeader id="what-title">What happens</SectionHeader>
        <p className="text-card font-semibold">We erase</p>
        <ul className="flex flex-col gap-1">
          {ERASED.map((line) => (
            <li key={line} className={LINE}>
              <span aria-hidden="true">·</span>
              {line}
            </li>
          ))}
        </ul>
        <p className="pt-2 text-card font-semibold">We must keep</p>
        {/* Kept for as long as the server's periods say, which arrive with the rest: the list's room is kept for it
            from the start, so nothing below moves when it does. */}
        {standing.data ? (
          <ul className={`flex flex-col gap-1 ${KEPT_ROOM}`}>
            {kept(standing.data).map((line) => (
              <li key={line} className={LINE}>
                <span aria-hidden="true">·</span>
                {line}
              </li>
            ))}
          </ul>
        ) : (
          <div className={`flex flex-col gap-1 ${KEPT_ROOM}`} role="status" aria-label="Loading">
            {[0, 1, 2, 3].map((key) => (
              <SkeletonLine key={key} size="small" width="w-5/6" />
            ))}
          </div>
        )}
      </Tile>
      <Tile
        as="section"
        aria-labelledby="delete-title"
        className="flex flex-col gap-2 md:p-6 xl:col-span-2 xl:p-6"
      >
        <SectionHeader id="delete-title">Your account</SectionHeader>
        {standing.data ? (
          <Deletion standing={standing.data} />
        ) : standing.isError ? (
          <ErrorState
            error={standing.error}
            what="where your account stands"
            onRetry={() => void standing.refetch()}
            retrying={standing.isFetching}
          />
        ) : (
          <div className="flex flex-col gap-2" role="status" aria-label="Loading where your account stands">
            <SkeletonLine size="small" width="w-full" />
            <SkeletonLine size="small" width="w-2/3" />
            <div className="h-touch" />
          </div>
        )}
      </Tile>
    </AccountFrame>
  );
}

function Deletion({ standing }: { standing: DeletionStanding }) {
  const [, navigate] = useLocation();
  const ask = useRequestDeletion();
  const cancel = useCancelDeletion();
  const request = standing.request;
  const error = ask.isError
    ? problemMessage(ask.error)
    : cancel.isError
      ? problemMessage(cancel.error)
      : undefined;
  const signInAgain = () =>
    void signOut().then(() => navigate(`/sign-in/?next=${encodeURIComponent("/account/delete/")}`));

  if (request?.state === "erasing") {
    return <p className="text-small">Your account is being deleted now.</p>;
  }
  if (request?.state === "scheduled" && request.deleteAfter) {
    return (
      <div className="flex flex-col gap-2">
        <p className="text-card font-semibold" data-testid="deletion-scheduled">
          Your account will be deleted on {formatDay(request.deleteAfter)}.
        </p>
        <p className="text-small text-ink-subtle">
          {request.legalOrder
            ? "A legal order requires it."
            : "Changed your mind? Cancel now, or with the link in our email, until then."}
        </p>
        <Waits waits={standing.waits} />
        {!request.legalOrder && (
          <Button
            variant="ghost"
            data-testid="keep-account"
            busy={cancel.isPending}
            onClick={() => cancel.mutate()}
          >
            Don&apos;t delete my account
          </Button>
        )}
        <p role="alert" className="min-h-4.5 text-caption text-danger">
          {error}
        </p>
      </div>
    );
  }
  const waiting = request?.state === "awaiting_confirmation";
  const blocked = standing.blockers.length > 0;
  return (
    <div className="flex flex-col gap-2" data-testid="deletion" data-state={request?.state ?? "none"}>
      {waiting ? (
        <p className="text-small">
          Check your email: we sent you a link to confirm. It works for a day. Then we wait{" "}
          {standing.waitingDays} days, and you can cancel any time until then.
        </p>
      ) : (
        <p className="text-small text-ink-subtle">
          We email you a link to confirm. Then we wait {standing.waitingDays} days before deleting anything,
          and you can cancel any time until then.
        </p>
      )}
      {standing.losses.map((loss) => (
        <p key={loss.code} className="text-small font-semibold text-ink">
          You give up <Money paise={loss.amountPaise} /> of free credit: it can&apos;t be paid out.
        </p>
      ))}
      <Waits waits={standing.waits} />
      {blocked && (
        <div className="flex flex-col gap-1">
          <p className="text-small font-semibold">First, this has to end:</p>
          <ul className="flex flex-col gap-1">
            {standing.blockers.map((blocker) => (
              <li key={`${blocker.code}${blocker.message}`} className={LINE} data-blocker={blocker.code}>
                <span aria-hidden="true">·</span>
                <span>
                  {blocker.message}
                  {blocker.code === "payout-method-needed" && (
                    <>
                      {" "}
                      <a className="font-semibold underline" href={hostLink(HOST_PATHS.payoutDetails)}>
                        Payout details
                      </a>
                    </>
                  )}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
      {standing.freshSignIn ? (
        <Button
          variant="danger"
          data-testid="delete-account"
          disabled={blocked}
          why="Something above stops it for now: once that's settled, you can delete it."
          busy={ask.isPending}
          onClick={() => ask.mutate()}
        >
          {waiting ? "Send the link again" : "Delete my account"}
        </Button>
      ) : (
        <>
          <p className="text-small text-ink-subtle">
            For your safety, sign in again first. It takes a moment.
          </p>
          <Button
            variant="ghost"
            data-testid="sign-in-again"
            disabled={blocked}
            why="Something above stops it for now: once that's settled, you can delete it."
            onClick={signInAgain}
          >
            Sign in again to continue
          </Button>
        </>
      )}
      <p role="alert" className="min-h-4.5 text-caption text-danger">
        {error}
      </p>
    </div>
  );
}

/**
 * What the erasure waits for once the wait is over (ADR 0040): a host's earnings paid to their UPI ID first, the part
 * still in its dispute window on the date the server gives. The words and dates are the server's.
 */
function Waits({ waits }: { waits: DeletionStanding["waits"] }) {
  if (waits.length === 0) {
    return null;
  }
  return (
    <div className="flex flex-col gap-1">
      <p className="text-small font-semibold">Before it&apos;s deleted:</p>
      <ul className="flex flex-col gap-1">
        {waits.map((wait) => (
          <li key={wait.code} className={LINE}>
            <span aria-hidden="true">·</span>
            <span>
              {wait.message}
              {wait.until && <> Expected by {formatDay(wait.until)}.</>}
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
}
