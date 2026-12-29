import type { ReactNode } from "react";
import { cn } from "@/lib/cn";

/**
 * Labels and their values (web/DESIGN.md "Components"), the one way on every site.
 *
 * `KeyValueList`: a record's fields, label beside value from 768 px (`columns`, the console's), or label at the start and
 * value at the end of one line (`split`, a request's or a price's breakdown), optionally with a line between rows.
 * `facts` puts each small label over its value, as many side by side as fit: a console record's.
 * `StatGrid` and `StatTile`: a few figures in one strip, each a label, its figure in tabular numbers and a line on it, the
 * same height loading and loaded.
 */
export type KeyValue = readonly [label: ReactNode, value: ReactNode];

export function KeyValueList({
  items,
  layout = "columns",
  divided = false,
  size = "small",
  className,
}: {
  items: readonly KeyValue[];
  layout?: "columns" | "split" | "facts";
  divided?: boolean;
  size?: "small" | "body";
  className?: string;
}) {
  if (layout === "facts") {
    return (
      <dl className="facts">
        {items.map(([label, value], index) => (
          <div key={typeof label === "string" ? label : index}>
            <dt>{label}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
    );
  }
  return (
    <dl
      className={cn(
        "flex flex-col",
        divided ? "divide-y divide-hairline" : "gap-2",
        size === "small" ? "text-small" : "text-body",
        className,
      )}
    >
      {items.map(([label, value], index) => (
        <div
          key={typeof label === "string" ? label : index}
          className={cn(
            layout === "columns"
              ? "flex flex-col md:flex-row md:gap-6"
              : "flex min-h-6 items-start justify-between gap-4",
            divided && "py-2",
          )}
        >
          {/* A long label wraps rather than pushing its value out of the card. */}
          <dt
            className={cn(
              "text-ink-subtle",
              layout === "columns" ? "md:w-40 md:shrink-0" : "max-w-3/5 shrink-0 break-words",
            )}
          >
            {label}
          </dt>
          <dd
            className={cn(
              "min-w-0",
              layout === "split" ? "flex-1 text-end font-medium break-words" : "break-words",
            )}
          >
            {value}
          </dd>
        </div>
      ))}
    </dl>
  );
}

/** Figures side by side in one strip, a hairline between two and one frame round them all; they wrap to fill each line. */
export function StatGrid({ children, className }: { children: ReactNode; className?: string }) {
  return <dl className={cn("figures", className)}>{children}</dl>;
}

export function StatTile({
  label,
  children,
  note,
  large = false,
  className,
}: {
  label: ReactNode;
  /** The figure: tabular, never counted up. */
  children: ReactNode;
  /** One line on it, which holds its place even when empty, so figures in a row line up. */
  note?: ReactNode;
  /** A page's own strip (an Overview): the figures are what the page is about. */
  large?: boolean;
  className?: string;
}) {
  return (
    <div className={className}>
      <dt className="text-small text-ink-subtle">{label}</dt>
      <dd className="flex flex-col">
        <div className={cn("tabular", large ? "text-title whitespace-nowrap" : "text-card font-semibold")}>
          {children}
        </div>
        {note !== undefined && <span className="min-h-4.5 text-caption text-ink-subtle">{note}</span>}
      </dd>
    </div>
  );
}
