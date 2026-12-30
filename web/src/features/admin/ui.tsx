import { KeyValueList, type KeyValue } from "@/components/ui/KeyValues";
import { Moment } from "@/components/ui/Time";
import { useQueryClient, type UseInfiniteQueryResult, type UseQueryResult } from "@tanstack/react-query";
import { Check, Copy } from "lucide-react";
import { PageHeader, SectionHeader, type Crumb } from "@/components/ui/Headers";
import { createContext, useContext, useId, useState, type ReactNode } from "react";
import { Link, useLocation, useSearch } from "wouter";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Skeleton } from "@/components/ui/Skeleton";
import { ErrorState as Reportable, StaleNotice, staleSince } from "@/components/ui/States";
import { cn } from "@/lib/cn";

import { recordHref } from "./links";
import { prefetchRecord } from "./recordQueries";
import { refusal } from "./ActionSheet";
import { word } from "./words";

export { Cell, Row, Table } from "./Table";
/** The console has no Help screen to report to. */
export function ErrorState(props: Parameters<typeof Reportable>[0]) {
  return <Reportable {...props} unreportable />;
}

/**
 * The console's building blocks (ADR 0027, ADR 0043): the same tokens as the app, but dense (smaller type, tighter
 * tables), for one person's tool. Every list and record has the four states of web/DESIGN.md: a skeleton of its shape while it loads,
 * why it's empty, what went wrong with a retry, and a line when the figures shown are stale.
 */

/** A record's frame while it's in the panel beside its list (Split.tsx); null on its own page. */
export const InPanel = createContext<
  | ((record: { kind: string; name?: string | null; action?: ReactNode; children: ReactNode }) => ReactNode)
  | null
>(null);

export function AdminPage({
  title,
  name,
  description,
  count,
  trail,
  action,
  children,
}: {
  /** The page's name, or a record's kind ("Host"). */
  title: string;
  /**
   * A record's own name, under its kind: what the page is titled and its tab named. `null` while the record loads, which
   * holds the name's line, so nothing moves when it arrives.
   */
  name?: string | null;
  /** What the page is for: behind the title's "?", never a paragraph on the page. */
  description?: ReactNode;
  /** How many the list holds so far (`countOf`), beside its title. */
  count?: string | null;
  /** The pages above a record's: its list, as breadcrumbs. */
  trail?: Crumb[];
  action?: ReactNode;
  children: ReactNode;
}) {
  const panel = useContext(InPanel);
  const record = name !== undefined;
  if (panel && (record || trail)) {
    return panel({ kind: title, name, action, children });
  }
  return (
    <div className={cn("flex flex-col gap-8", (record || trail) && "record")}>
      <PageHeader
        dense
        title={
          record ? (
            <>
              {/* A record with no name of its own goes by its kind and the end of its id: "Session …0000c001". */}
              <span className={name?.startsWith("…") ? undefined : "sr-only"}>{title}</span> {name ?? "…"}
            </>
          ) : (
            title
          )
        }
        tabTitle={record ? `${name ?? title} · ${title} · Admin` : `${title} · Admin`}
        crumb={record ? (name ?? title) : title}
        description={description}
        count={count}
        trail={trail}
        action={action}
      />
      {children}
    </div>
  );
}

/** How many a paged list holds so far, for its title: "12", or "50+" while there are more pages to read. */
export function countOf<P>(
  query: UseInfiniteQueryResult<{ pages: P[] }>,
  items: (page: P) => unknown[],
): string | null {
  if (query.data === undefined) {
    return null;
  }
  const shown = query.data.pages.reduce((sum, page) => sum + items(page).length, 0);
  return query.hasNextPage ? `${shown}+` : `${shown}`;
}

export function Section({
  testId,
  title,
  children,
  action,
  help,
}: {
  title: string;
  children: ReactNode;
  action?: ReactNode;
  /** What the section is about, behind a "?" beside its title. */
  help?: ReactNode;
  /** Where a test finds it, when its title is words that change. */
  testId?: string;
}) {
  const id = useId();
  return (
    // Its title, then its content, apart by space alone (web/DESIGN.md "Lists"): never a box round a table.
    <section aria-labelledby={id} data-testid={testId} className="admin-section flex min-w-0 flex-col gap-2">
      <SectionHeader id={id} action={action} description={help}>
        {title}
      </SectionHeader>
      <div className="flex min-w-0 flex-col gap-4">{children}</div>
    </section>
  );
}

/**
 * What a record holds, each a small label over its value, side by side in as many columns as fit: a record's facts are read
 * at a glance over what's under them, never down one tall column (web/DESIGN.md "Records").
 */
export function Facts({ items }: { items: readonly KeyValue[] }) {
  return <KeyValueList layout="facts" items={items} />;
}

/** A loading table: its header and `rows` grey rows, each a row's height, announced as loading `what`. */
export function TableSkeleton({ what, rows = 5 }: { what: string; rows?: number }) {
  return (
    <div role="status" aria-label={`Loading ${what}`} data-testid="loading" className="flex flex-col gap-1">
      {Array.from({ length: rows + 1 }, (_, index) => (
        <Skeleton key={index} className="h-9 w-full" />
      ))}
    </div>
  );
}

/**
 * One query's states around its content: loading, error with a retry, empty, and stale. `isEmpty` says when the data
 * has nothing to show.
 */
/**
 * What a screen shows under its main list or record, drawn once that has arrived (or failed), so it never sits under the
 * loading skeleton and then jumps down the page.
 */
export function Below({
  query,
  children,
}: {
  query: UseQueryResult | UseInfiniteQueryResult;
  children: ReactNode;
}) {
  return query.isPending ? null : <>{children}</>;
}

export function QueryView<T>({
  query,
  what,
  isEmpty,
  empty,
  skeleton,
  children,
}: {
  query: UseQueryResult<T> | UseInfiniteQueryResult<T>;
  what: string;
  isEmpty?: (data: T) => boolean;
  empty?: ReactNode;
  skeleton?: ReactNode;
  children: (data: T) => ReactNode;
}) {
  if (query.isPending) {
    return <>{skeleton ?? <TableSkeleton what={what} />}</>;
  }
  if (query.data === undefined) {
    return (
      <ErrorState
        error={query.error}
        what={what}
        onRetry={() => void query.refetch()}
        retrying={query.isFetching}
      />
    );
  }
  const stale = staleSince(query);
  return (
    <div className="query">
      {stale !== null && <StaleNotice updatedAt={stale} />}
      {isEmpty?.(query.data) ? empty : children(query.data)}
      {"hasNextPage" in query && query.hasNextPage && (
        <Button
          variant="secondary"
          className="self-start"
          busy={query.isFetchingNextPage}
          onClick={() => void query.fetchNextPage()}
          data-testid="show-more"
        >
          Show more
        </Button>
      )}
    </div>
  );
}

/** A paged list: the pages so far, flattened, with "Show more" while there's a next page. */
export function PagedView<P, T>({
  query,
  what,
  items,
  empty,
  children,
}: {
  query: UseInfiniteQueryResult<{ pages: P[] }>;
  what: string;
  items: (page: P) => T[];
  empty: ReactNode;
  children: (rows: T[]) => ReactNode;
}) {
  if (query.isPending) {
    return <TableSkeleton what={what} />;
  }
  if (query.data === undefined) {
    return (
      <ErrorState
        error={query.error}
        what={what}
        onRetry={() => void query.refetch()}
        retrying={query.isFetching}
      />
    );
  }
  const rows = query.data.pages.flatMap(items);
  const stale = staleSince(query);
  return (
    <div className="flex flex-col gap-2">
      {stale !== null && <StaleNotice updatedAt={stale} />}
      {rows.length === 0 ? empty : children(rows)}
      {query.hasNextPage && (
        <Button
          variant="secondary"
          className="self-start"
          busy={query.isFetchingNextPage}
          onClick={() => void query.fetchNextPage()}
          data-testid="show-more"
        >
          Show more
        </Button>
      )}
    </div>
  );
}

/** What went wrong, in the console's one way of saying it; nothing while there's no problem. */
export function Problem({ error }: { error: unknown }) {
  return error === null || error === undefined ? null : <Banner tone="danger">{refusal(error)}</Banner>;
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  // A quiet line where the rows would be, between the list's own rules.
  return (
    <div className="flex flex-col gap-1 border-y border-hairline py-4" data-testid="empty">
      <p className="text-small font-medium text-ink">{title}</p>
      {children && <p className="max-w-prose text-caption text-ink-subtle">{children}</p>}
    </div>
  );
}

/** A row's record address that keeps the list as it stands (its filters and order), so the record opens beside it. */
function besideTheList(href: string, path: string, search: string): string {
  const [to, query = ""] = href.split("?");
  if (to !== path) {
    return href;
  }
  const next = new URLSearchParams(search);
  next.delete("tab");
  new URLSearchParams(query).forEach((value, key) => next.set(key, value));
  return `${to}?${next.toString()}`;
}

/**
 * A row's link to its record: a 44 px target, like every control (web/DESIGN.md "Shapes and space"), shown as the
 * pointer comes over its row (`row-action`); a press anywhere on the row follows it. On a laptop the record opens in the
 * panel beside the list (`ListAndRecord`).
 */
export function RowLink({ href, children }: { href: string; children: ReactNode }) {
  const ask = usePrefetchRecord(href);
  const [path] = useLocation();
  const search = useSearch();
  return (
    <Link
      href={besideTheList(href, path, search)}
      state={{ panel: true }}
      onPointerEnter={ask}
      onFocus={ask}
      className="row-action inline-flex min-h-7 items-center font-medium pointer-coarse:min-h-touch underline-offset-4 hover:underline"
    >
      {children}
    </Link>
  );
}

/** Asks for the record a link opens as it's pointed at or focused, so it's usually there when it opens. */
function usePrefetchRecord(href: string): () => void {
  const client = useQueryClient();
  return () => prefetchRecord(client, href);
}

/** An id's link to its record. */
function RecordLink({ href, children }: { href: string; children: ReactNode }) {
  const ask = usePrefetchRecord(href);
  return (
    <Link
      href={href}
      onPointerEnter={ask}
      onFocus={ask}
      className="inline-flex min-h-6 min-w-6 items-center underline"
    >
      {children}
    </Link>
  );
}

/** Copies an id with one click, and says it has. */
function CopyId({ value }: { value: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <button
      type="button"
      aria-label={copied ? "Copied" : `Copy the id …${value.slice(-8)}`}
      data-testid="copy-id"
      data-state={copied ? "copied" : undefined}
      title="Copy the whole id"
      onClick={() => {
        void navigator.clipboard.writeText(value).then(() => {
          setCopied(true);
          setTimeout(() => setCopied(false), 1_500);
        });
      }}
      className="ms-1 inline-flex min-h-6 min-w-6 items-center justify-center rounded-control align-middle text-ink-tertiary hover:text-ink"
    >
      {copied ? <Check aria-hidden="true" size={14} /> : <Copy aria-hidden="true" size={14} />}
    </button>
  );
}

/** An id, shortened to its last 8 characters for reading, whole in its title and for screen readers, copied in one click. */
export function Id({ value, page, label }: { value: string; page?: string; label?: string }) {
  const shown = (
    <span className={label ? undefined : "tabular"} title={value}>
      <span aria-hidden={label ? undefined : true}>{label ?? `…${value.slice(-8)}`}</span>
      {!label && <span className="sr-only">{value}</span>}
    </span>
  );
  return (
    <span className={cn("inline-flex items-center", !label && "whitespace-nowrap")}>
      {page ? <RecordLink href={recordHref(page, value)}>{shown}</RecordLink> : shown}
      <CopyId value={value} />
    </span>
  );
}

/** A record's id as its page shows it, with any spaces a paste brought. */
const ID = "\\s*[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\s*";
/** What a field takes when it isn't any words: the browser checks it as its form is sent, and says what's wrong beside it. */
const TAKES = {
  id: { pattern: ID, title: "A record's whole id, as its page copies it." },
  day: { type: "date" },
  // Where a browser has no month picker, it's typed.
  month: {
    type: "month",
    pattern: "\\d{4}-\\d{2}",
    placeholder: "2026-09",
    title: "A year and month, like 2026-09.",
  },
} as const;
/** Whether it's a whole id, for what isn't in the form that's sent. */
export const isId = (value: string) => new RegExp(`^${ID}$`).test(value);

/** One small labelled field of a search form, or of a sheet: its width at most, never wider than the screen. */
export function SmallField({
  label,
  name,
  value,
  onChange,
  placeholder,
  type = "text",
  takes,
  required = false,
  readOnly = false,
  inputMode,
  width = "w-56",
}: {
  label: string;
  /** Its name in the form, which tests and tools find it by. */
  name?: string;
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  type?: string;
  /** A record's id, or a day or month picked from a calendar: anything else is refused here, before it's sent. */
  takes?: keyof typeof TAKES;
  required?: boolean;
  readOnly?: boolean;
  inputMode?: "text" | "numeric" | "decimal";
  width?: string;
}) {
  const id = useId();
  return (
    <div className="small-field">
      <label htmlFor={id} className="text-caption font-medium text-ink-subtle">
        {label}
      </label>
      <input
        id={id}
        name={name}
        type={type}
        {...(takes ? TAKES[takes] : {})}
        required={required}
        readOnly={readOnly}
        value={value}
        inputMode={inputMode}
        placeholder={placeholder}
        onChange={(event) => onChange(event.target.value)}
        className={cn(
          "min-h-control max-w-full rounded-control border border-control bg-surface-1 px-2 text-small text-ink placeholder:text-ink-tertiary pointer-coarse:min-h-touch",
          width,
        )}
      />
    </div>
  );
}

/** One small labelled choice of a search form. */
export function SmallSelect({
  label,
  name,
  value,
  onChange,
  options,
  required = false,
}: {
  label: string;
  /** Its name in the form, which tests and tools find it by. */
  name?: string;
  value: string;
  onChange: (value: string) => void;
  options: [string, string][];
  /** One must be chosen: its "Choose…" isn't an answer. */
  required?: boolean;
}) {
  const id = useId();
  return (
    <div className="small-field">
      <label htmlFor={id} className="text-caption font-medium text-ink-subtle">
        {label}
      </label>
      <select
        id={id}
        name={name}
        value={value}
        required={required}
        onChange={(event) => onChange(event.target.value)}
        className="min-h-control max-w-full rounded-control border border-control bg-surface-1 px-2 text-small text-ink pointer-coarse:min-h-touch"
      >
        {options.map(([option, text]) => (
          <option key={option} value={option}>
            {text}
          </option>
        ))}
      </select>
    </div>
  );
}

/** Which currency a total is in, once the ledger has more than one: two are never added together (ADR 0066). */
export function CurrencyChoice({
  currencies,
  value,
  onChange,
}: {
  currencies: string[];
  value: string;
  onChange: (currency: string) => void;
}) {
  return currencies.length < 2 ? null : (
    <SmallSelect
      label="Currency"
      value={value}
      onChange={onChange}
      options={currencies.map((currency) => [currency, currency])}
    />
  );
}

/** A session's changes of state, oldest first, each with when and why, from the append-only timeline. */
export function Timeline({
  events,
}: {
  events: { at: string; from?: string | null; to: string; reason: string }[];
}) {
  return (
    <ol className="flex flex-col gap-2 text-small">
      {events.map((event, index) => (
        <li key={`${event.at}-${index}`} className="flex flex-wrap gap-x-2">
          <Moment value={event.at} className="tabular text-ink-subtle" />
          <span className="font-medium">
            {event.from && <span>{word(event.from)}</span>}
            {event.from && " → "}
            {word(event.to)}
          </span>
          <span className="text-ink-subtle">{word(event.reason)}</span>
        </li>
      ))}
    </ol>
  );
}
