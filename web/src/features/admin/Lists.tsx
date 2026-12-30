import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useId, useState } from "react";
import { useLocation } from "wouter";
import { ApiError } from "@/api/errors";
import { X } from "lucide-react";
import { Button } from "@/components/ui/Button";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { useAddress, useListName } from "./listView";
import { useCan } from "./permissions";
import { Problem, isId } from "./ui";
import { WORDS } from "./words";

/** What a list's export gives: the filters in the address, under the names the server's list knows them by. */
function filtersFromAddress(
  params: URLSearchParams,
  known: Record<string, string>,
  tagName: string,
): Record<string, string> {
  const filters: Record<string, string> = {};
  Object.entries(known).forEach(([param, filter]) => {
    const value = params.get(param);
    if (value) {
      filters[filter] = value;
    }
  });
  const tag = params.get(tagName);
  if (tag) {
    filters.tag = tag;
  }
  return filters;
}

/** A filter's value as its chip says it: a code in words, an id by its end, anything typed in quotes. */
/** What a filter's chip says it narrows by: a code in words when it is one, otherwise what was typed, untranslated. */
function ShownValue({ value }: { value: string }) {
  if (Object.hasOwn(WORDS, value)) {
    return <>{WORDS[value]}</>;
  }
  return <span translate="no">{isId(value) ? `…${value.trim().slice(-8)}` : `“${value}”`}</span>;
}

/** Each filter's name, as its chip says it. A list's `filters` may name only these, so every chip's name is translated. */
const FILTER_NAMES = {
  query: "Search",
  status: "Status",
  state: "State",
  topic: "Topic",
  number: "Number",
  user: "User",
  userId: "User",
  session: "Session",
  host: "Host",
  agentVersion: "Agent version",
  distroVersion: "Distro version",
  gpuModel: "GPU model",
  driverVersion: "Driver version",
  blocklistVersion: "Blocklist version",
  offline: "Offline",
  severity: "Severity",
  area: "Area",
  assignee: "Assignee",
  reported: "Reported",
} as const;

export type FilterName = keyof typeof FILTER_NAMES;

/**
 * Under every list's filters (ADR 0057): the filters it is narrowed by, each a chip that takes it off, then, quieter, which
 * tag, a saved view, and a CSV of what it shows. The export goes through the same action sheet as any action, with its
 * reason, step-up and approval; the server decides what comes of it.
 */
export function ListBar({
  list,
  filters = {},
  extra = {},
  tags = true,
}: {
  /** The server's name for this list. */
  list: string;
  /** From a filter's name in the address to its name on the server, for the export. */
  filters?: Partial<Record<FilterName, string>>;
  /** Filters the screen works out itself, by their names on the server: a date range, say. */
  extra?: Record<string, string>;
  tags?: boolean;
}) {
  const can = useCan();
  const client = useQueryClient();
  const id = useId();
  const [params, write] = useAddress();
  const name = useListName();
  const [path, navigate] = useLocation();
  const [exporting, setExporting] = useState(false);
  const [saving, setSaving] = useState("");
  const [shared, setShared] = useState(false);
  const [saveOpen, setSaveOpen] = useState(false);
  const [problem, setProblem] = useState<unknown>(null);
  const views = useQuery({
    queryKey: [ADMIN, "views", list],
    queryFn: () => adminData(adminApi.GET("/admin/v1/views", { params: { query: { list } } })),
    staleTime: 60_000,
  });
  const vocabulary = useQuery({
    queryKey: [ADMIN, "tags"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/tags")),
    enabled: tags && can("notes.read"),
    staleTime: 60_000,
  });
  const save = async () => {
    setProblem(null);
    try {
      await adminData(
        adminApi.POST("/admin/v1/views", {
          body: { list, name: saving.trim(), shared, query: params.toString() },
        }),
      );
      setSaving("");
      await client.invalidateQueries({ queryKey: [ADMIN, "views", list] });
    } catch (failed) {
      setProblem(failed);
    }
  };
  const remove = async (view: string) => {
    setProblem(null);
    try {
      const { error, response } = await adminApi.DELETE("/admin/v1/views/{id}", {
        params: { path: { id: view } },
      });
      if (!response.ok) {
        throw ApiError.of(response.status, error);
      }
      await client.invalidateQueries({ queryKey: [ADMIN, "views", list] });
    } catch (failed) {
      setProblem(failed);
    }
  };
  const mine = views.data?.views ?? [];
  const active = (Object.keys(filters) as FilterName[]).filter((param) => (params.get(param) ?? "") !== "");
  return (
    <div className="flex flex-wrap items-center gap-2 text-small">
      {active.length > 0 && (
        <ul aria-label="Filters" className="flex flex-wrap items-center gap-2">
          {active.map((param) => (
            <li key={param}>
              <button
                type="button"
                title="Remove this filter"
                onClick={() => write((next) => next.delete(param))}
                className="list-chip"
              >
                {FILTER_NAMES[param]}: <ShownValue value={params.get(param) ?? ""} />
                <X aria-hidden="true" className="size-4 text-ink-subtle" strokeWidth={1.75} />
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="ms-auto flex flex-wrap items-center gap-2">
        {tags && can("notes.read") && (vocabulary.data?.tags.length ?? 0) > 0 && (
          <select
            aria-label="Tag"
            name="tag"
            value={params.get(name("tag")) ?? ""}
            onChange={(event) =>
              write((next) => {
                if (event.target.value === "") {
                  next.delete(name("tag"));
                } else {
                  next.set(name("tag"), event.target.value);
                }
              })
            }
            className="list-select"
          >
            <option value="">Any tag</option>
            {vocabulary.data?.tags.map((tag) => (
              <option key={tag.id} value={tag.id}>
                {tag.label}
              </option>
            ))}
          </select>
        )}
        {mine.length > 0 && (
          <select
            aria-label="Saved view"
            value=""
            onChange={(event) => {
              const view = mine.find((candidate) => candidate.id === event.target.value);
              if (view) {
                navigate(view.query ? `${path}?${view.query}` : path);
              }
            }}
            className="list-select"
          >
            <option value="">Saved views</option>
            {mine.map((view) => (
              <option key={view.id} value={view.id}>
                {view.name}
                {view.shared ? " (shared)" : ""}
              </option>
            ))}
          </select>
        )}
        {mine
          .filter((view) => view.mine)
          .slice(0, 1)
          .map((view) => (
            <Button
              key={view.id}
              data-testid="delete-view"
              variant="quiet"
              onClick={() => void remove(view.id)}
            >
              Delete “{view.name}”
            </Button>
          ))}
        {/* Saving a view is now and then: behind its own line, so the list's toolbar stays one row on a phone. */}
        <details
          className="group"
          open={saveOpen}
          onToggle={(event) => setSaveOpen(event.currentTarget.open)}
        >
          <summary data-testid="save-view" className="list-fold">
            Save view
          </summary>
          {/* Only while open: a closed fold's fields would be in the page but out of the keyboard's reach. */}
          {saveOpen && (
            <form
              className="flex flex-wrap items-end gap-2 pt-2"
              onSubmit={(event) => {
                event.preventDefault();
                if (saving.trim() !== "") {
                  void save();
                }
              }}
            >
              <label htmlFor={id} className="flex flex-col gap-1 text-caption text-ink-subtle">
                View name
                <input
                  id={id}
                  name="view-name"
                  value={saving}
                  maxLength={80}
                  onChange={(event) => setSaving(event.target.value)}
                  className="list-select"
                />
              </label>
              <label className="flex min-h-touch items-center gap-2 md:min-h-control">
                <input
                  type="checkbox"
                  checked={shared}
                  onChange={(event) => setShared(event.target.checked)}
                />
                Shared
              </label>
              <Button data-testid="save" type="submit" variant="secondary">
                Save
              </Button>
            </form>
          )}
        </details>
        {can("export.create") && (
          <Button data-testid="export-csv" variant="secondary" onClick={() => setExporting(true)}>
            Export CSV
          </Button>
        )}
      </div>
      <Problem error={problem} />
      <ActionSheet
        open={exporting}
        onOpenChange={setExporting}
        title="Export this list"
        change="A CSV of this list, at most 50,000 rows, personal data masked. With personal data in it, another admin approves it first."
        confirm="Export"
        onConfirm={async (reason) => {
          await fetchExport(
            list,
            { ...filtersFromAddress(params, filters, name("tag")), ...extra },
            params.get(name("sort")),
            reason,
          );
        }}
      />
    </div>
  );
}

/** Asks for the file: a list without personal data downloads now; the sheet says when one with it goes to another admin. */
async function fetchExport(
  list: string,
  filters: Record<string, string>,
  sort: string | null,
  reason: string,
): Promise<void> {
  const {
    data: body,
    error,
    response,
  } = await adminApi.POST("/admin/v1/exports", {
    body: { list, filters, reason, ...(sort ? { sort } : {}) },
    parseAs: "stream",
  });
  if (response.status === 202) {
    return;
  }
  if (!response.ok || !body) {
    throw ApiError.of(response.status, error);
  }
  const url = URL.createObjectURL(await new Response(body).blob());
  try {
    const link = document.createElement("a");
    link.href = url;
    link.download = `${list}.csv`;
    link.click();
  } finally {
    URL.revokeObjectURL(url);
  }
}
