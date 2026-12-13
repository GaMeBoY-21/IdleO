import { say } from "virtual:words";
import { Plus } from "lucide-react";
import type { UseQueryResult } from "@tanstack/react-query";
import type { Wallet } from "@/api/queries";
import { useServiceStatus } from "@/api/status";
import { buttonClasses } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { Skeleton } from "@/components/ui/Skeleton";
import { Tag } from "@/components/ui/StatusChip";
import { Tile } from "@/components/ui/Tile";
import { AppLink } from "@/components/ui/AppLink";
import { cn } from "@/lib/cn";

/**
 * Credit on a laptop's Home, the top row's first card (web/DESIGN.md "Home"): what can be spent, as one large number,
 * then on one muted line what's on hold, bought and free, only the parts that aren't zero, and none when the one part is
 * the number itself; all the server's. "Add credit" opens Credit; while top-ups are paused for the pilot (ADR 0070) the
 * card says "Free credit" instead.
 */
export function CreditPanel({ wallet }: { wallet: UseQueryResult<Wallet> }) {
  const data = wallet.data;
  const freeCreditOnly = useServiceStatus().data?.held.includes("topups") === true;
  const parts = data
    ? [
        { paise: data.reservedPaise, what: say("on hold") },
        { paise: data.boughtPaise, what: say("bought") },
        { paise: data.freePaise, what: say("free credit") },
      ].filter((part) => part.paise > 0)
    : [];
  const shown = parts.length === 1 && parts[0]?.paise === data?.availablePaise ? [] : parts;
  return (
    <Tile as="section" size="lg" aria-labelledby="credit-title" className="flex flex-col gap-4">
      <div className="flex min-h-control items-center justify-between gap-2">
        <h2 id="credit-title" className="text-small font-medium text-ink-subtle">
          Credit
        </h2>
        {freeCreditOnly ? (
          <Tag>Free credit</Tag>
        ) : (
          <AppLink href="/credit/" className={cn(buttonClasses("secondary"), "gap-1")}>
            <Plus aria-hidden="true" className="size-4" strokeWidth={1.75} />
            Add credit
          </AppLink>
        )}
      </div>
      <div className="flex flex-col gap-1">
        <span className="flex min-h-11 items-center text-hero tabular">
          {data ? (
            <>
              <span className="sr-only">Available: </span>
              <Money paise={data.availablePaise} />
            </>
          ) : wallet.isError ? (
            <span className="text-small text-ink-subtle">Couldn&apos;t load your credit</span>
          ) : (
            <Skeleton className="h-10 w-48" />
          )}
        </span>
        <span className="min-h-5 text-small text-ink-subtle tabular">
          {shown.map((part, index) => (
            <span key={part.what}>
              {index > 0 && " · "}
              <Money paise={part.paise} /> {part.what}
            </span>
          ))}
        </span>
      </div>
    </Tile>
  );
}
