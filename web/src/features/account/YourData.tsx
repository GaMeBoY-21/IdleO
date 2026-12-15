import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
import { SectionHeader } from "@/components/ui/Headers";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import {
  useDownloadExport,
  useExports,
  useRequestExport,
  useYourData,
  type DataExport,
  type YourData as Data,
} from "@/api/privacy";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button } from "@/components/ui/Button";
import { Tile } from "@/components/ui/Tile";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { formatBytes } from "@/lib/bytes";
import { problemMessage } from "@/lib/problems";
import { formatCount } from "@/lib/region";
import { formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";

/** The groups, as the server names them, in the person's words; the server sends them in this order. */
export const GROUP_TITLES: Record<string, string> = {
  account: "Your account",
  sessions: "Sessions",
  files: "Files",
  money: "Money",
  hosting: "Hosting",
  messages: "Messages",
  reports: "Reports and ratings",
};

const ROW = "flex min-h-24 flex-col gap-1 py-4";

/**
 * Account → Your data (ADR 0037): everything we hold about the person, by kind, with how much and since when; the
 * whole of it as one file, made in the background and emailed when ready; and the way to delete the account. Each row
 * keeps room for three lines, loading or loaded, so nothing moves when the figures arrive, and none of it is cut short.
 */
export function YourData() {
  useTitle("Your data");
  const painted = useAfterPaint();
  const held = useYourData(painted);
  const exports = useExports(painted);
  const since = staleSince(held, exports);

  return (
    <AccountFrame
      trail={[{ label: "Account", href: "/account/" }]}
      title="Your data"
      className="xl:grid xl:grid-cols-3 xl:items-start"
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      <Tile
        as="section"
        aria-labelledby="held-title"
        className="flex flex-col gap-1 md:p-6 xl:col-span-2 xl:p-8"
      >
        <SectionHeader id="held-title">What we hold</SectionHeader>
        <p className="mb-2 max-w-prose text-small text-ink-subtle">
          Everything we keep about you. Correct your name in Profile; to change your email, contact us.
        </p>
        {held.data ? (
          <Groups data={held.data} />
        ) : held.isError ? (
          <ErrorState
            error={held.error}
            what="what we hold"
            onRetry={() => void held.refetch()}
            retrying={held.isFetching}
          />
        ) : (
          <div
            className="flex flex-col divide-y divide-hairline"
            role="status"
            aria-label="Loading what we hold"
          >
            {Object.keys(GROUP_TITLES).map((group) => (
              <div key={group} className={ROW}>
                <SkeletonLine size="card" width="w-1/3" />
                <SkeletonLine size="small" width="w-2/3" />
              </div>
            ))}
          </div>
        )}
      </Tile>
      <div className="flex flex-col gap-4 xl:col-span-1">
        <Tile as="section" aria-labelledby="download-title" className="flex flex-col gap-2 md:p-6 xl:p-8">
          <SectionHeader id="download-title">Download my data</SectionHeader>
          <p className="max-w-prose text-small text-ink-subtle">
            One file with all of it, and links to your files that work for 7 days. We make it in the
            background and email you when it&apos;s ready. You can ask once a day.
          </p>
          <ExportBox exports={exports} />
        </Tile>
        <Tile as="section" aria-labelledby="delete-title" className="flex flex-col gap-1 md:p-6 xl:p-8">
          <SectionHeader id="delete-title">Delete my account</SectionHeader>
          <Link href="/account/delete/" className="flex min-h-touch items-center gap-2 hover:bg-surface-2">
            <p className="flex-1 text-small text-ink-subtle">
              What&apos;s erased, what we must keep, and the 7 days you have to change your mind.
            </p>
            <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
          </Link>
        </Tile>
      </div>
    </AccountFrame>
  );
}

/**
 * What we hold as one table (web/DESIGN.md "Tables"): a heading row a kind, then a row a thing we keep, with how many and
 * the first and latest dates, so it reads like a statement rather than a database dump. A kind with nothing says so.
 */
function Groups({ data }: { data: Data }) {
  return (
    <DataTable
      caption="What we hold about you"
      columns={[
        { label: "What" },
        { label: "How many", numeric: true, width: "w-24" },
        { label: "First", width: "w-32", wide: true },
        { label: "Latest", width: "w-32", wide: true },
      ]}
    >
      {data.groups.flatMap((group) => {
        const items = group.items.filter((item) => item.count > 0);
        return [
          <tr key={group.group} data-group={group.group} data-held={items.length}>
            <th scope="colgroup" colSpan={4} className="pt-6 pb-2 text-start text-small font-medium text-ink">
              {GROUP_TITLES[group.group] ?? group.group}
            </th>
          </tr>,
          ...(items.length === 0
            ? [
                <DataRow key={`${group.group}-none`}>
                  <DataCell className="text-ink-subtle">Nothing</DataCell>
                  <DataCell />
                  <DataCell className="hidden md:table-cell" />
                  <DataCell className="hidden md:table-cell" />
                </DataRow>,
              ]
            : items.map((item) => (
                <DataRow key={`${group.group}-${item.label}`}>
                  <DataCell className="text-ink-muted">
                    {item.label.charAt(0).toUpperCase()}
                    {item.label.slice(1)}
                  </DataCell>
                  <DataCell numeric>{formatCount(item.count)}</DataCell>
                  <DataCell className="hidden text-ink-subtle tabular md:table-cell">
                    {item.earliest ? formatDay(item.earliest) : "—"}
                  </DataCell>
                  <DataCell className="hidden text-ink-subtle tabular md:table-cell">
                    {item.latest ? formatDay(item.latest) : "—"}
                  </DataCell>
                </DataRow>
              ))),
        ];
      })}
    </DataTable>
  );
}

function ExportBox({ exports }: { exports: ReturnType<typeof useExports> }) {
  const request = useRequestExport();
  const download = useDownloadExport();
  const latest: DataExport | undefined = exports.data?.exports[0];

  const save = (id: string) =>
    download.mutate(id, {
      onSuccess: (link) => {
        window.location.assign(link.url);
        download.reset();
      },
    });

  if (exports.isError && !exports.data) {
    return (
      <ErrorState
        error={exports.error}
        what="your exports"
        onRetry={() => void exports.refetch()}
        retrying={exports.isFetching}
      />
    );
  }
  const status = !exports.data
    ? null
    : latest?.state === "requested"
      ? "Being made. We'll email you when it's ready."
      : latest?.state === "ready" && latest.expiresAt
        ? `Ready${latest.sizeBytes ? `, ${formatBytes(latest.sizeBytes)}` : ""}. Kept until ${formatDay(latest.expiresAt)}.`
        : latest?.state === "failed"
          ? "We couldn't make your last one. Ask again."
          : "Nothing made yet.";
  const error = request.isError
    ? problemMessage(request.error)
    : download.isError
      ? problemMessage(download.error)
      : undefined;
  return (
    <div className="flex flex-col gap-2">
      <p className="min-h-10 text-small" aria-live="polite" data-testid="export" data-state={latest?.state}>
        {status ?? <SkeletonLine size="small" width="w-2/3" />}
      </p>
      <div className="flex flex-wrap gap-2">
        {latest?.state === "ready" ? (
          <Button data-testid="download-export" busy={download.isPending} onClick={() => save(latest.id)}>
            Download
          </Button>
        ) : (
          <Button
            data-testid="make-export"
            disabled={!exports.data || latest?.state === "requested"}
            why={
              latest?.state === "requested"
                ? "Your file is being made"
                : "We don't know yet whether you have one already"
            }
            busy={request.isPending}
            onClick={() => request.mutate()}
          >
            Make my file
          </Button>
        )}
      </div>
      <p role="alert" className="min-h-4.5 text-caption text-danger">
        {error}
      </p>
    </div>
  );
}
