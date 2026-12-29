import { Link } from "wouter";
import { useUploadPages } from "@/api/queries";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button, buttonClasses } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useNow } from "@/lib/clock";
import { useTitle } from "@/lib/title";
import { Page } from "@/components/shell/AppShell";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { formatBytes } from "@/lib/bytes";
import { formatCount } from "@/lib/region";
import { useWide } from "@/lib/media";
import { FileRow } from "./FileRow";

/**
 * My files (ADR 0022): the folders and files the renter has uploaded, kept to use again in later sessions until 30
 * days after a session last used them. Name, size, files, when last used, and Delete. Reached from the account menu
 * and from an input's "From My files" when renting a GPU.
 */
export function MyFiles() {
  useTitle("My files");
  const pages = useUploadPages();
  const now = useNow("half-minute");
  const uploads = pages.data?.pages.flatMap((page) => page.uploads);
  const since = staleSince(pages);

  const wide = useWide();
  const body = (
    <>
      {since !== null && <StaleNotice updatedAt={since} />}
      <p className="min-h-20 max-w-prose text-small text-ink-subtle md:min-h-5">
        Each is deleted 30 days after a session last used it.
        <span className="md:hidden">
          {" "}
          To use one again, choose From My files when you rent a GPU, or Run again on a finished session.
        </span>
        {/* A line of its own on a phone, held while it loads: added to the sentence, it could wrap and push the list
            down, by the font the phone has. */}
        <span className="block min-h-5 text-ink tabular md:inline md:min-h-0">
          {uploads && uploads.length > 0 && (
            <>
              {" "}
              {uploads.length === 1 ? "1 upload" : `${formatCount(uploads.length)} uploads`}
              {pages.hasNextPage ? " so far" : ""},{" "}
              {formatBytes(uploads.reduce((sum, upload) => sum + upload.sizeBytes, 0))}.
            </>
          )}
        </span>
      </p>
      {uploads ? (
        uploads.length === 0 ? (
          <EmptyState
            panel
            title="Nothing here yet"
            action={
              <Link href="/browse/" className={buttonClasses("primary")}>
                Pick a GPU
              </Link>
            }
          >
            Files you upload when you rent a GPU stay here.
          </EmptyState>
        ) : (
          <div className="flex flex-col gap-4">
            <DataTable caption="Your files" columns={COLUMNS}>
              {uploads.map((upload) => (
                <FileRow key={upload.id} upload={upload} now={now} />
              ))}
            </DataTable>
            {pages.hasNextPage && (
              <Button
                variant="secondary"
                className="self-center"
                busy={pages.isFetchingNextPage}
                onClick={() => void pages.fetchNextPage()}
              >
                Show more
              </Button>
            )}
            {pages.isFetchNextPageError && (
              <p className="text-small text-danger" role="alert">
                We couldn&apos;t load more of your files. Try again.
              </p>
            )}
          </div>
        )
      ) : pages.isError ? (
        <ErrorState
          error={pages.error}
          what="your files"
          onRetry={() => void pages.refetch()}
          retrying={pages.isFetching}
        />
      ) : (
        <div role="status" aria-label="Loading your files">
          <DataTable caption="Your files" columns={COLUMNS}>
            {[0, 1, 2].map((key) => (
              <DataRow key={key}>
                <DataCell>
                  <SkeletonLine size="small" width="w-1/2" />
                  <span className="md:hidden">
                    <SkeletonLine size="caption" width="w-2/3" />
                  </span>
                </DataCell>
                {[0, 1, 2, 3].map((cell) => (
                  <DataCell key={cell} className="hidden md:table-cell" />
                ))}
                {/* As tall as the row's button. */}
                <DataCell className="h-10 pointer-coarse:h-12" />
              </DataRow>
            ))}
          </DataTable>
        </div>
      )}
    </>
  );
  if (!wide) {
    return <AccountFrame title="My files">{body}</AccountFrame>;
  }
  // From 768 px a tab of its own (ADR 0058).
  return (
    <Page
      title="My files"
      action={
        uploads?.length === 0 ? undefined : (
          <Link href="/browse/" className={buttonClasses("secondary")}>
            Pick a GPU for one of these
          </Link>
        )
      }
    >
      <div className="flex flex-col gap-4">{body}</div>
    </Page>
  );
}

const COLUMNS = [
  { label: "Name" },
  { label: "Last used", width: "w-40", wide: true },
  { label: "Deleted on", width: "w-40", wide: true },
  { label: "Files", numeric: true, width: "w-24", wide: true },
  { label: "Size", numeric: true, width: "w-28", wide: true },
  { label: "Action", hidden: true, width: "w-24" },
];
