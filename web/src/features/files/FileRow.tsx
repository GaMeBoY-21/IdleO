import { breakable } from "@/lib/breakable";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { FileText, Folder } from "lucide-react";
import { useState } from "react";
import { api } from "@/api/client";
import { ApiError } from "@/api/errors";
import { keys, type UploadInfo } from "@/api/queries";
import { Button } from "@/components/ui/Button";
import { DataCell, DataRow } from "@/components/ui/DataTable";
import { RelativeTime } from "@/components/ui/Time";
import { formatBytes } from "@/lib/bytes";
import { formatCount } from "@/lib/region";
import { formatDay } from "@/lib/time";
import { problemMessage } from "@/lib/problems";
import { uploadFacts, uploadName } from "@/lib/uploads";

/** `DELETE /v1/uploads/{id}`: a 204, or the problem (upload-in-use while a session that hasn't ended uses it). */
async function deleteUpload(id: string): Promise<void> {
  const { error, response } = await api.DELETE("/v1/uploads/{id}", { params: { path: { id } } });
  if (!response.ok) {
    throw ApiError.of(response.status, error);
  }
}

/**
 * One upload in My files: its name, size, files and when it was last used, and Delete. Deleting can't be undone, so
 * it asks once more in the row itself, not in a dialog (web/DESIGN.md principle 5).
 */
export function FileRow({ upload, now }: { upload: UploadInfo; now: number }) {
  const client = useQueryClient();
  const [confirming, setConfirming] = useState(false);
  const remove = useMutation({
    mutationFn: () => deleteUpload(upload.id),
    onSuccess: () => {
      client.removeQueries({ queryKey: ["upload", upload.id] });
      return client.invalidateQueries({ queryKey: keys.uploads });
    },
    onSettled: () => setConfirming(false),
  });
  const name = uploadName(upload);
  const Icon = upload.fileCount > 1 ? Folder : FileText;

  return (
    <>
      <DataRow>
        <DataCell className="max-w-0">
          <span className="flex items-center gap-2">
            <Icon aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
            <span className="flex min-w-0 flex-col">
              <span className="font-medium break-words text-ink">{breakable(name)}</span>
              <span className="text-caption text-ink-subtle tabular md:hidden">
                {uploadFacts(upload, now)}
              </span>
            </span>
          </span>
        </DataCell>
        <DataCell className="hidden text-ink-subtle md:table-cell">
          {upload.status === "pending" ? (
            "still uploading"
          ) : upload.lastUsedAt ? (
            <RelativeTime value={upload.lastUsedAt} />
          ) : (
            "not used yet"
          )}
        </DataCell>
        <DataCell className="hidden text-ink-subtle md:table-cell">{formatDay(upload.expiresAt)}</DataCell>
        <DataCell numeric className="hidden text-ink-muted md:table-cell">
          {formatCount(upload.fileCount)}
        </DataCell>
        <DataCell numeric className="hidden text-ink-muted md:table-cell">
          {formatBytes(upload.sizeBytes)}
        </DataCell>
        <DataCell className="text-end whitespace-nowrap">
          {confirming ? (
            <>
              <Button variant="quiet" onClick={() => setConfirming(false)} data-testid="keep">
                Keep
              </Button>
              <Button
                variant="danger"
                busy={remove.isPending}
                onClick={() => remove.mutate()}
                data-testid="confirm"
              >
                Delete for good
              </Button>
            </>
          ) : (
            <Button
              variant="quiet"
              aria-label={`Delete ${name}`}
              onClick={() => setConfirming(true)}
              data-testid="delete"
            >
              Delete
            </Button>
          )}
        </DataCell>
      </DataRow>
      {remove.isError && (
        <tr>
          <td colSpan={6} className="py-2 text-small text-danger">
            <p role="alert">{problemMessage(remove.error)}</p>
          </td>
        </tr>
      )}
    </>
  );
}
