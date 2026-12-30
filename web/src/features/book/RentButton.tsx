import { Plus } from "lucide-react";
import type { ReactNode } from "react";
import { useLocation, useSearch } from "wouter";
import { ApiError } from "@/api/errors";
import { askForCredit, useTopUps } from "@/api/top-ups";
import { AppLink } from "@/components/ui/AppLink";
import { Banner } from "@/components/ui/Banner";
import { Button, buttonClasses } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { cn } from "@/lib/cn";
import { formatMoney } from "@/lib/money";
import { problemMessage } from "@/lib/problems";
import { siteLink } from "@/lib/site-links";
import { fieldOf } from "./params";
import type { QuoteState } from "./useQuote";

/** Refused for answers this screen asks for, which say so themselves; anything else is said at the button. */
export const settingsRefused = (error: unknown) =>
  error instanceof ApiError &&
  error.type === "/problems/validation-failed" &&
  error.errors.some((each) => fieldOf(each.field) !== null);

/** Why this GPU can't be rented as things stand; null when it can. */
export type Blocked = "gone" | "price" | "too-big" | null;

/**
 * "Rent this GPU", the screen's one primary button, and the line under it: what's held while it runs and the credit
 * there is, both from the quote. It waits, saying why, while an upload is going ("Waiting for your upload… 64%"), while the
 * GPU can't be rented (it went, its price went up, the model doesn't fit it) and when the credit is short (both figures).
 * While the files are still going up in pieces it says when renting opens ("You can rent in about 6 min", the server's
 * figure); pressed then, it's rented once it opens, and can be taken back (ADR 0104).
 * With answers still to give it can be pressed, and pressing points at them. Above the button, how it's charged
 * and that the Terms say what isn't allowed (their words are the lawyer's, only linked here); who could look at the job is
 * said beside What to run (RentForm). It sits above so the line under the button, which can wrap
 * once the quote arrives, has nothing below it to move.
 */
export function RentButton({
  quote,
  uploadingPercent,
  blocked,
  busy,
  error,
  onRent,
  queued,
  onUnqueue,
  laptop,
}: {
  quote: QuoteState | null;
  uploadingPercent: number | null;
  blocked: Blocked;
  busy: boolean;
  error: unknown;
  onRent: () => void;
  /** Pressed before renting opened, and waiting for it. */
  queued: boolean;
  onUnqueue: () => void;
  laptop: boolean;
}) {
  const [pathname] = useLocation();
  const search = useSearch();
  const quoted = quote?.kind === "quoted" ? quote.quote : null;
  const short = quoted !== null && !quoted.enoughCredit;
  // Short of credit isn't a dead end (web/DESIGN.md "Buttons"): the button becomes the fix, which comes back here. While
  // no credit can be added (ADR 0070) there's nothing to press, and the line under it says whom to ask.
  const topUps = useTopUps();
  const canAdd = blocked === null && short && topUps === "open";
  const more = quoted && short ? Math.max(0, quoted.holdPaise - quoted.availablePaise) : 0;
  const here = `${pathname}${search ? `?${search}` : ""}`;
  const arriving = quoted?.arriving ?? null;
  const notOpen = arriving !== null && arriving.opensInSeconds !== 0;
  const opensIn = notOpen ? inAbout(arriving.opensInSeconds) : null;
  const waiting =
    queued ||
    blocked !== null ||
    short ||
    uploadingPercent !== null ||
    quote?.kind === "loading" ||
    (quote?.kind === "error" && !settingsRefused(quote.error));

  let line: ReactNode;
  if (blocked !== null) {
    line = WHY[blocked];
  } else if (quote === null || (quote.kind === "error" && settingsRefused(quote.error))) {
    line = "Answer the questions to see what's held while it runs.";
  } else if (quote.kind === "loading") {
    line = <SkeletonLine size={laptop ? "small" : "caption"} width="w-3/4" />;
  } else if (quote.kind === "error") {
    line = <Why error={quote.error} />;
  } else if (short) {
    line = (
      <>
        <Money paise={quote.quote.holdPaise} /> is held while it runs, and you have{" "}
        <Money paise={quote.quote.availablePaise} />. You need <Money paise={more} /> more, or a lower budget.
        {topUps === "held" && <> {askForCredit()}</>}
      </>
    );
  } else {
    line = (
      <>
        <Money paise={quote.quote.holdPaise} /> is held while it runs. You have{" "}
        <Money paise={quote.quote.availablePaise} />.
        {queued && " We'll rent this GPU as soon as it opens, if it's still free. Keep this tab open."}
        {!queued && notOpen && " Your files are still going up: press now and we'll rent it when it opens."}
      </>
    );
  }

  return (
    <div className="flex flex-col gap-2">
      {error !== null && !settingsRefused(error) && (
        <Banner tone="danger">
          <Why error={error} />
        </Banner>
      )}
      <p className="text-caption text-ink-subtle">
        Charged by the minute, only while it runs. What isn&apos;t allowed is in{" "}
        <a href={siteLink("/terms/")} target="_blank" rel="noreferrer" className="underline">
          the Terms
        </a>
        .
      </p>
      {canAdd ? (
        <AppLink
          href={`/credit/?next=${encodeURIComponent(here)}`}
          className={cn(buttonClasses("primary", true, true), "tabular")}
        >
          <Plus aria-hidden="true" className="size-4" strokeWidth={2} />
          Add {formatMoney(more)} credit
        </AppLink>
      ) : (
        <Button
          variant="primary"
          block
          large
          data-testid="request"
          disabled={waiting}
          why={
            queued ? "It's rented as soon as it opens" : waitingWhy(blocked, uploadingPercent, quote, short)
          }
          busy={busy}
          onClick={onRent}
        >
          {uploadingPercent !== null && blocked === null ? (
            <span className="tabular">Waiting for your upload… {uploadingPercent}%</span>
          ) : queued ? (
            <span className="tabular">{opensIn ? `Renting ${opensIn}` : "Renting when it opens"}</span>
          ) : notOpen && blocked === null ? (
            <span className="tabular">{opensIn ? `You can rent ${opensIn}` : "Rent when it opens"}</span>
          ) : (
            "Rent this GPU"
          )}
        </Button>
      )}
      {queued && (
        <Button variant="quiet" data-testid="unqueue" onClick={onUnqueue}>
          Don&apos;t rent it
        </Button>
      )}
      <div
        aria-live="polite"
        className={cn("tabular text-ink-subtle", laptop ? "min-h-5 text-small" : "min-h-4.5 text-caption")}
      >
        {line}
      </div>
    </div>
  );
}

/** What went wrong, and for a token typed where it would be kept and shown, where it goes instead (ADR 0088). */
function Why({ error }: { error: unknown }) {
  return (
    <>
      {problemMessage(error)}
      {error instanceof ApiError && error.type === "/problems/token-in-parameter" && (
        <>
          {" "}
          <AppLink href="/account/secrets/" className="font-semibold underline">
            Open Secrets
          </AppLink>
        </>
      )}
    </>
  );
}

/** "in about 6 min", from the server's seconds; null until it has seen how fast the upload is. */
function inAbout(seconds: number | null | undefined): string | null {
  return seconds == null ? null : `in about ${Math.max(1, Math.ceil(seconds / 60))} min`;
}

const WHY: Record<NonNullable<Blocked>, string> = {
  gone: "Nothing is rented or held. What you filled in is kept.",
  price: "Say yes to the new price first.",
  "too-big": "Your model needs more GPU memory than this one has.",
};

/** Why "Rent this GPU" can't be pressed yet, for its hover and focus. */
function waitingWhy(
  blocked: Blocked,
  uploadingPercent: number | null,
  quote: QuoteState | null,
  short: boolean,
): string | undefined {
  if (blocked !== null) {
    return WHY[blocked];
  }
  if (uploadingPercent !== null) {
    return "It can be rented once your upload has finished";
  }
  if (short) {
    return "You don't have enough credit for this";
  }
  if (quote?.kind === "loading") {
    return "Checking it's still free";
  }
  if (quote?.kind === "error") {
    return "The price couldn't be worked out";
  }
  return undefined;
}
