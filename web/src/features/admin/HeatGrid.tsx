import { Link } from "wouter";
import type { components } from "@/api/schema.gen";
import { cn } from "@/lib/cn";
import { hourHere } from "@/lib/time";
import { Empty } from "./ui";

/**
 * The control room's heat maps (ADR 0056): a chart drawn as a table, so a screen reader reads it cell by cell. It's the
 * one table that isn't DataTable: a grid of shaded hours, not a list of records (eslint-rules/one-component.js).
 */
type HeatCell = components["schemas"]["ControlRoomCell"];

const SHADES = ["", "bg-live/10", "bg-live/15", "bg-live/20", "bg-live/30"];

/** UTC's hours, as the API counts them, in the order and the words of the reader's own day. */
const hoursHere = () =>
  Array.from({ length: 24 }, (_, hour) => ({ hour, ...hourHere(hour) })).sort((a, b) => a.at - b.at);

/**
 * A GPU model by hour of the reader's day, each cell only a shade of its share of the busiest: its number is on hover and
 * read out, never printed in the cell. The models' column is one width and the hours share the rest, so a row's name
 * sits beside its cells. With nothing to shade, one line (`empty`) instead of an empty grid.
 */
export function Heatmap({
  caption,
  name,
  cells,
  empty,
  href,
}: {
  caption: string;
  /** Its name for tests and tools, in no language. */
  name: string;
  cells: HeatCell[];
  /** What the one line says when nothing was counted ("No hosts online in the last 7 days"). */
  empty: string;
  /** The list behind a cell, when it has one: the cell then opens it. */
  href?: (model: string, hour: number) => string | null;
}) {
  const hours = hoursHere();
  const rows = [...new Set(cells.map((cell) => cell.model))].sort();
  const most = Math.max(0, ...cells.map((cell) => cell.value));
  if (most === 0) {
    return <Empty title={empty} />;
  }
  return (
    // Wider than a phone, so it scrolls sideways, by keyboard too.
    <div
      className="relative min-w-0 overflow-x-auto"
      role="region"
      aria-label={caption}
      data-table={name}
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex
      tabIndex={0}
    >
      <table className="w-full min-w-card table-fixed border-collapse text-caption">
        <caption className="pb-2 text-start text-small font-semibold">{caption}</caption>
        <thead>
          <tr>
            <th scope="col" className="w-48 pe-2 text-start font-medium">
              GPU
            </th>
            {hours.map(({ hour, label }, index) => (
              <th key={hour} scope="col" className="text-start font-normal whitespace-nowrap text-ink-subtle">
                {index % 6 === 0 ? label : <span className="sr-only">{label}</span>}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((model) => (
            <tr key={model}>
              <th scope="row" className="truncate pe-2 text-start font-medium" title={model}>
                {model}
              </th>
              {hours.map(({ hour, label }) => {
                const value = cells.find((cell) => cell.model === model && cell.hour === hour)?.value ?? 0;
                const shade = value === 0 ? 0 : Math.max(1, Math.ceil((4 * value) / most));
                const said = `${model} at ${label}: ${Math.round(value * 10) / 10}`;
                const to = value > 0 ? href?.(model, hour) : null;
                return (
                  <td key={hour} title={said} className={cn("h-6 border border-hairline p-0", SHADES[shade])}>
                    {to ? (
                      <Link href={to} className="block h-6 w-full">
                        <span className="sr-only">{said}: open these bookings</span>
                      </Link>
                    ) : (
                      <span className="sr-only">{said}</span>
                    )}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
