import type { ReactNode } from "react";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";

/**
 * One section of Account (web/DESIGN.md "Account"): a card with its title, an action beside it where the section has one,
 * and its rows under it, a hairline between each. A row is its label and value at the start and one quiet button at the
 * end (`ROW`, NameRow.tsx). The danger zone's title is in the danger colour; nothing else of it is.
 */
export function SettingsCard({
  id,
  title,
  action,
  danger = false,
  children,
}: {
  id: string;
  title: ReactNode;
  action?: ReactNode;
  danger?: boolean;
  children: ReactNode;
}) {
  return (
    <Tile as="section" aria-labelledby={id} className="flex flex-col px-6 pt-4 pb-2">
      <div className="flex min-h-control items-center justify-between gap-4 pb-2">
        <h2 id={id} className={cn("text-section", danger && "text-danger")}>
          {title}
        </h2>
        {action}
      </div>
      <div className="flex flex-col divide-y divide-hairline border-t border-hairline">{children}</div>
    </Tile>
  );
}
