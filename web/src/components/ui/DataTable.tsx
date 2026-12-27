import type { HTMLAttributes, ReactNode } from "react";
import { cn } from "@/lib/cn";

/**
 * A table (web/DESIGN.md "Tables"), one way on every site: a caption for screen readers, quiet 12 px headings, a
 * 36 px row (44 on a tablet) with a hairline between rows and a quiet hover, and numbers aligned right in tabular figures, so their
 * digits line up. The console's dense table (features/admin/Table.tsx: columns to show, pin and resize, sorting, saved
 * views, bulk selection and long lists drawn as they scroll) is this one with those features on top: its headings and
 * cells take the classes below.
 */
export interface Column {
  label: ReactNode;
  /** A number: its heading and cells align right. */
  numeric?: boolean;
  /** Read out, not shown (an actions column). */
  hidden?: boolean;
  /** A fixed width (a `w-*` class), so the columns are the design's, not the browser's guess. */
  width?: string;
  /** Folded away on a phone: its cells take `hidden md:table-cell` too. */
  wide?: boolean;
}

/** A heading's own classes; its alignment is its column's (start, or end for a number), never both. */
export const HEADING = "py-2 pe-4 text-caption font-medium text-ink-subtle last:pe-0";
export const NUMERIC = "text-end tabular";

export function DataTable({
  caption,
  columns,
  children,
  className,
  fixed = false,
}: {
  caption: string;
  columns: readonly Column[];
  children: ReactNode;
  className?: string;
  /** Its columns keep their widths whatever arrives in them: for a table that loads with its headings already drawn. */
  fixed?: boolean;
}) {
  return (
    // A wide table scrolls sideways in its own box, by keyboard too.
    <div
      role="region"
      aria-label={caption}
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- a wide table scrolls; the keyboard must reach it
      tabIndex={0}
      className={cn("relative overflow-x-auto", className)}
    >
      <table className={cn("w-full border-collapse text-small", fixed && "table-fixed")}>
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr className="border-b border-hairline">
            {columns.map((column, index) => (
              <th
                key={index}
                scope="col"
                className={cn(
                  HEADING,
                  column.numeric ? NUMERIC : "text-start",
                  column.width,
                  column.wide && "hidden md:table-cell",
                )}
              >
                {/* A hidden heading keeps its cell, so its column keeps its width; only its words are hidden. */}
                {column.hidden ? <span className="sr-only">{column.label}</span> : column.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="divide-y divide-hairline">{children}</tbody>
      </table>
    </div>
  );
}

export function DataRow({ children, className, ...rest }: HTMLAttributes<HTMLTableRowElement>) {
  return (
    <tr {...rest} className={cn("h-11 hover:bg-surface-2 xl:h-9", className)}>
      {children}
    </tr>
  );
}

export function DataCell({
  children,
  numeric = false,
  className,
}: {
  children?: ReactNode;
  numeric?: boolean;
  className?: string;
}) {
  return (
    <td className={cn("py-1 pe-4 align-middle last:pe-0", numeric && NUMERIC, className)}>{children}</td>
  );
}

/** A heading row that groups the rows under it ("Sessions", "Money"), across every column. */
export function DataGroup({ label, span }: { label: ReactNode; span: number }) {
  return (
    <tr>
      <th
        scope="colgroup"
        colSpan={span}
        className="pt-6 pb-2 text-start text-small font-medium text-ink-subtle"
      >
        {label}
      </th>
    </tr>
  );
}
