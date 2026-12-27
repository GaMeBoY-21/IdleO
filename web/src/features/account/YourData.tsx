import { SettingsSection } from "./SettingsSection";
import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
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

const ROW = "flex h-11 flex-col justify-center xl:h-9";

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
    <AccountFrame trail={[{ label: "Account", href: "/account/" }]} title="Your data">
      {since !== null && <StaleNotice updatedAt={since} />}
      <SettingsSection
        id="download-title"
        title="Download my data"
        rows={false}
        description="One file of everything, emailed when it's ready. Once a day."
      >
        <ExportBox exports={exports} />
      </SettingsSection>
      <SettingsSection id="delete-title" title="Delete my account">
        <Link href="/account/delete/" className="setting rounded-control hover:bg-surface-2">
          <p className="flex-1 text-body">
            What&apos;s erased, what we must keep, and 7 days to change your mind
          </p>
          <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
        </Link>
      </SettingsSection>
      {/* As long as what we hold, so it's last and nothing moves as it arrives. */}
      <SettingsSection
        id="held-title"
        title="What we hold"
        rows={false}
        description="Everything we keep about you, by kind, with how much and since when."
      >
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
                <SkeletonLine size="small" width="w-2/3" />
              </div>
            ))}
          </div>
        )}
      </SettingsSection>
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
        { label: "First", width: "w-40", wide: true },
        { label: "Latest", width: "w-40", wide: true },
        { label: "How many", numeric: true, width: "w-24" },
      ]}
    >
      {data.groups.flatMap((group) =>
        group.items
          .filter((item) => item.count > 0)
          .map((item, index, items) => (
            // A kind's first row says what kind it is and how many things it holds, for anyone reading the page's
            // structure; the reader sees one plain list of what we keep.
            <DataRow
              key={`${group.group}-${item.label}`}
              data-group={index === 0 ? group.group : undefined}
              data-held={index === 0 ? items.length : undefined}
            >
              <DataCell className="text-ink">
                {item.label.charAt(0).toUpperCase()}
                {item.label.slice(1)}
              </DataCell>
              <DataCell className="hidden text-ink-subtle tabular md:table-cell">
                {item.earliest ? formatDay(item.earliest) : "—"}
              </DataCell>
              <DataCell className="hidden text-ink-subtle tabular md:table-cell">
                {item.latest ? formatDay(item.latest) : "—"}
              </DataCell>
              <DataCell numeric>{formatCount(item.count)}</DataCell>
            </DataRow>
          )),
      )}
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
    <div className="flex flex-wrap items-center justify-between gap-4">
      <p
        className="min-h-12 min-w-0 flex-1 content-center text-body md:min-h-6"
        aria-live="polite"
        data-testid="export"
        data-state={latest?.state}
      >
        {status ?? <SkeletonLine size="body" width="w-2/3" />}
      </p>
      <div className="flex flex-wrap gap-2">
        {latest?.state === "ready" ? (
          <Button
            className="min-w-32"
            data-testid="download-export"
            busy={download.isPending}
            onClick={() => save(latest.id)}
          >
            Download
          </Button>
        ) : (
          <Button
            className="min-w-32"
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
      <p role="alert" className="w-full text-small text-danger empty:hidden">
        {error}
      </p>
    </div>
  );
}
