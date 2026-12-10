import { say } from "virtual:words";
import { Plus } from "lucide-react";
import type { UseQueryResult } from "@tanstack/react-query";
import type { Wallet } from "@/api/queries";
import { buttonClasses } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { Skeleton } from "@/components/ui/Skeleton";
import { Tile, TileLabel } from "@/components/ui/Tile";
import { AppLink } from "@/components/ui/AppLink";
import { cn } from "@/lib/cn";

/**
 * Credit on a laptop's Home, one card (web/DESIGN.md "Type"): what can be spent, then on one line what's on hold, bought
 * and free, only the parts that aren't zero, all the server's. "Add credit" opens Credit.
 */
export function CreditPanel({ wallet }: { wallet: UseQueryResult<Wallet> }) {
  const data = wallet.data;
  const parts = data
    ? [
        { paise: data.reservedPaise, what: say("on hold") },
        { paise: data.boughtPaise, what: say("bought") },
        { paise: data.freePaise, what: say("free credit") },
      ].filter((part) => part.paise > 0)
    : [];
  return (
    <Tile size="lg" aria-labelledby="credit-title" className="flex flex-col gap-4">
      <div className="flex items-center justify-between gap-2">
        <TileLabel id="credit-title">Credit</TileLabel>
        <AppLink href="/credit/" className={cn(buttonClasses("secondary"), "gap-1")}>
          <Plus aria-hidden="true" className="size-4" strokeWidth={1.75} />
          Add credit
        </AppLink>
      </div>
      <div className="flex flex-col gap-1">
        <span className="flex min-h-9 items-center text-title tabular">
          {data ? (
            <>
              <span className="sr-only">Available: </span>
              <Money paise={data.availablePaise} />
            </>
          ) : wallet.isError ? (
            <span className="text-small text-ink-subtle">Couldn&apos;t load your credit</span>
          ) : (
            <Skeleton className="h-8 w-40" />
          )}
        </span>
        <span className="min-h-5 text-small text-ink-subtle tabular">
          {parts.map((part, index) => (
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
