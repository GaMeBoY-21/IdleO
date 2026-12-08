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

/** A GPU model by hour of the reader's day, each cell shaded by its share of the busiest, with its value for a screen reader. */
export function Heatmap({
  caption,
  cells,
  href,
}: {
  caption: string;
  cells: HeatCell[];
  /** The list behind a cell, when it has one: its number then opens it. */
  href?: (model: string, hour: number) => string | null;
}) {
  const hours = hoursHere();
  const rows = [...new Set(cells.map((cell) => cell.model))].sort();
  const most = Math.max(0, ...cells.map((cell) => cell.value));
  if (rows.length === 0) {
    return <Empty title={caption}>Nothing in the last 7 days yet.</Empty>;
  }
  return (
    // Wider than a phone, so it scrolls sideways, by keyboard too.
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex
    <div className="relative min-w-0 overflow-x-auto" role="region" aria-label={caption} tabIndex={0}>
      <table className="w-full border-collapse text-caption">
        <caption className="pb-2 text-start text-small font-semibold">{caption}</caption>
        <thead>
          <tr>
            <th scope="col" className="pe-2 text-start font-medium">
              GPU model
            </th>
            {hours.map(({ hour, label }, index) => (
              <th key={hour} scope="col" className="w-6 text-center font-normal text-ink-subtle">
                {index % 6 === 0 ? label : <span className="sr-only">{label}</span>}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((model) => (
            <tr key={model}>
              <th scope="row" className="pe-2 text-start font-medium whitespace-nowrap">
                {model}
              </th>
              {hours.map(({ hour, label }) => {
                const value = cells.find((cell) => cell.model === model && cell.hour === hour)?.value ?? 0;
                const shade = most === 0 || value === 0 ? 0 : Math.max(1, Math.ceil((4 * value) / most));
                return (
                  <td key={hour} className={cn("h-6 border border-hairline p-0", SHADES[shade])}>
                    {value > 0 && href?.(model, hour) ? (
                      <Link
                        href={href(model, hour) ?? ""}
                        className="flex h-6 w-full items-center justify-center text-caption tabular"
                        title={`${model} at ${label}: ${value}`}
                      >
                        {value}
                        <span className="sr-only">
                          {" "}
                          at {label}, {model}: open these bookings
                        </span>
                      </Link>
                    ) : (
                      value > 0 && (
                        <span className="flex h-6 items-center justify-center text-caption tabular">
                          {Math.round(value * 10) / 10}
                          <span className="sr-only"> at {label}</span>
                        </span>
                      )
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
