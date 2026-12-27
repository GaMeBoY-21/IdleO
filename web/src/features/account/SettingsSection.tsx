import type { ReactNode } from "react";
import { cn } from "@/lib/cn";

/**
 * One section of Account (web/DESIGN.md "Settings"): its name, what it's about and its action at the start, its rows
 * beside them from 1200 px and under them below that, a hairline between each. No box: the hairline over it is what sets
 * it apart. A row is its label, its value and one quiet button at the end (`ROW`, NameRow.tsx). The danger zone's title is
 * in the danger colour; nothing else of it is.
 */
export function SettingsSection({
  id,
  title,
  description,
  action,
  danger = false,
  rows = true,
  children,
}: {
  id: string;
  title: ReactNode;
  /** One or two lines on what it's about, under its name. */
  description?: ReactNode;
  action?: ReactNode;
  danger?: boolean;
  /** Its children are rows, with a hairline between them; not for a form or a table, which have their own spacing. */
  rows?: boolean;
  children: ReactNode;
}) {
  return (
    <section aria-labelledby={id} className="settings-section">
      <div className="settings-about">
        <h2 id={id} className={cn("text-section", danger && "text-danger")}>
          {title}
        </h2>
        {description && <p className="text-small text-ink-subtle">{description}</p>}
        {action}
      </div>
      <div className={cn("flex min-w-0 flex-col", rows ? "divide-y divide-hairline" : "gap-4 xl:pt-4")}>
        {children}
      </div>
    </section>
  );
}
