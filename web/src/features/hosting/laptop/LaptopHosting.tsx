import type { ReactNode } from "react";
import { Plus } from "lucide-react";
import type { Host, OwnerEarnings } from "@/api/hosting";
import { FIT_FRAME } from "@/components/shell/Layout";
import { AppLink } from "@/components/ui/AppLink";
import { buttonClasses } from "@/components/ui/Button";
import { PageHeader, SectionHeader } from "@/components/ui/Headers";
import { cn } from "@/lib/cn";
import { HOST_PATHS } from "@/sites/host/paths";
import { EarningsStrip, HelpTile, OutlookStrip } from "./HomeCards";
import { LaptopTable, LaptopTableSkeleton } from "./LaptopTable";

const COLUMN = cn(FIT_FRAME, "flex flex-col gap-8");

/** The host site's one main action, at the top of Home and of Laptops. */
export function AddButton() {
  return (
    <AppLink href={HOST_PATHS.add} className={buttonClasses("primary")}>
      <Plus aria-hidden="true" className="size-4" strokeWidth={2} />
      Add a laptop
    </AppLink>
  );
}

/** With no laptop yet: what hosting is and what a laptop needs, in one frame, under the page's title. */
export function LaptopPitch({ title, checklist }: { title: string; checklist?: ReactNode }) {
  return (
    <div className={COLUMN}>
      <PageHeader title={title} action={<AddButton />} />
      <section aria-labelledby="pitch-title" className="figures">
        <div className="figure-wide">
          <h2 id="pitch-title" className="text-section">
            Earn from the GPU you aren&apos;t using
          </h2>
          <p className="max-w-prose text-small text-ink-subtle">
            Add a gaming laptop or desktop with an NVIDIA GPU of 4 GB or more, GTX 16 or newer. Renters&apos;
            jobs run in a locked box, never in your files, and you set the price. Pause or take it back
            whenever you like.
          </p>
        </div>
        <div className="figure-wide">
          <h3 className="text-section">What it needs</h3>
          <ul className="flex flex-col gap-1 text-small text-ink-subtle">
            <li>Windows 10 or 11</li>
            <li>An NVIDIA card, GTX 16 or newer, with 4 GB or more</li>
            <li>Plugged in, with an internet connection that stays on</li>
            <li>About 5 minutes: you approve it in your browser</li>
          </ul>
        </div>
      </section>
      {checklist}
    </div>
  );
}

/**
 * The host site's home from 768 px (web/DESIGN.md "Overview"): what it earned in one strip (this week, pending, the next
 * payout, 8 weeks of bars), the laptops as one table, then the demand for the first one's GPU, its score and the last
 * payouts in one frame; and a new host's checklist beside Help. Every figure is the server's; what isn't the first paint's
 * is asked for once the screen has painted.
 */
export function LaptopHosting({
  machines,
  owner,
  enabled,
  restoredAt,
  checklist,
}: {
  machines: Host[] | undefined;
  owner: OwnerEarnings | undefined;
  enabled: boolean;
  /** When figures restored from an earlier visit are from, until fresh ones arrive. */
  restoredAt: number | null;
  /** The first run's checklist (FirstRun), drawn beside Help while it has steps left. */
  checklist: ReactNode;
}) {
  return (
    <div className={COLUMN}>
      <PageHeader title="Hosting" action={<AddButton />} />
      <EarningsStrip owner={owner} enabled={enabled} restoredAt={restoredAt} />
      <section aria-labelledby="machines-title" className="flex flex-col gap-2">
        <SectionHeader id="machines-title">Your laptops</SectionHeader>
        {machines === undefined ? (
          <LaptopTableSkeleton />
        ) : (
          <LaptopTable machines={machines} enabled={enabled} />
        )}
      </section>
      <OutlookStrip host={machines?.[0]} enabled={enabled} />
      <div className="grid grid-cols-1 items-start gap-8 xl:cols-book">
        <div className="empty:hidden">{checklist}</div>
        <HelpTile />
      </div>
    </div>
  );
}
