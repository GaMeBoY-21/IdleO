import { Maximize2, X } from "lucide-react";
import { useCallback, useEffect, type ReactNode } from "react";
import { Link, useLocation, useSearch } from "wouter";
import { useLaptop } from "@/lib/media";
import { isTyping } from "./Keys";
import { InPanel } from "./ui";

/** A record in the panel beside its list: its kind and name, its actions, a way to its whole page, and Close (Esc). */
function PanelRecord({
  kind,
  name,
  action,
  close,
  children,
}: {
  kind: string;
  name?: string | null | undefined;
  action?: ReactNode;
  close: () => void;
  children: ReactNode;
}) {
  const [path] = useLocation();
  const search = useSearch();
  const icon =
    "inline-flex size-8 items-center justify-center rounded-control text-ink-subtle transition-colors duration-press hover:bg-surface-2 hover:text-ink";
  return (
    <div className="flex flex-col gap-6">
      <div className="flex items-start justify-between gap-2">
        {name === undefined ? (
          <h2 className="min-w-0 text-figure break-words">{kind}</h2>
        ) : (
          <div className="min-w-0">
            <p className="text-caption font-semibold text-ink-subtle">{kind}</p>
            <h2 className="text-figure break-words">{name ?? "…"}</h2>
          </div>
        )}
        <div className="flex shrink-0 flex-wrap items-center justify-end gap-1">
          {action}
          <Link
            href={`${path}?${search}`}
            state={null}
            className={icon}
            aria-label="Open its own page"
            title="Open its own page"
          >
            <Maximize2 aria-hidden="true" className="size-4" strokeWidth={1.75} />
          </Link>
          <button type="button" onClick={close} className={icon} aria-label="Close" title="Close (Esc)">
            <X aria-hidden="true" className="size-4" strokeWidth={1.75} />
          </button>
        </div>
      </div>
      {children}
    </div>
  );
}

/**
 * A list, and the record one of its rows opened (ADR 0057): on a laptop, a record opened from its list's row opens in a
 * panel beside the list, which keeps its filters, its order and its place; Esc or Close puts it away. A record's own
 * address, typed or shared, opens its whole page, as does a phone or a tablet.
 */
export function ListAndRecord({
  id,
  list,
  record,
  label,
}: {
  id: string | null;
  list: ReactNode;
  record: (id: string) => ReactNode;
  /** What the panel holds, for screen readers: "User". */
  label: string;
}) {
  const laptop = useLaptop();
  const [path, navigate] = useLocation();
  const search = useSearch();
  const opened =
    typeof window !== "undefined" && (window.history.state as { panel?: boolean } | null)?.panel === true;
  const panel = id !== null && laptop && opened;
  const close = useCallback(() => {
    const next = new URLSearchParams(search);
    next.delete("id");
    next.delete("tab");
    const rest = next.toString();
    navigate(rest ? `${path}?${rest}` : path);
  }, [navigate, path, search]);
  const frame = useCallback(
    (record: { kind: string; name?: string | null; action?: ReactNode; children: ReactNode }) => (
      <PanelRecord {...record} close={close} />
    ),
    [close],
  );
  useEffect(() => {
    if (!panel) {
      return undefined;
    }
    const onKey = (event: KeyboardEvent) => {
      if (
        event.key === "Escape" &&
        !event.defaultPrevented &&
        !isTyping(event.target) &&
        document.querySelector("[role=dialog]") === null
      ) {
        close();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [panel, close]);
  if (id !== null && !panel) {
    return <>{record(id)}</>;
  }
  // The list keeps its place in the tree whether or not the panel is open, so opening one never redraws it from the top.
  return (
    <div className={panel ? "cols-split grid items-start gap-6" : "contents"}>
      <div className={panel ? "min-w-0" : "contents"}>{list}</div>
      {panel && (
        <InPanel.Provider value={frame}>
          <aside
            key={id}
            aria-label={label}
            className="admin-table-window sticky top-0 min-w-0 overflow-y-auto rounded-card border border-hairline bg-surface-1 p-6"
          >
            {record(id)}
          </aside>
        </InPanel.Provider>
      )}
    </div>
  );
}
