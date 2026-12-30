import { useState } from "react";
import { problemMessage } from "@/lib/problems";
import { adminApi, adminData } from "./api";

/** A ticket's screenshots and log: only ever downloaded, by a link that lasts a few minutes (ADR 0106). */
export function TicketFiles({ ticket, files }: { ticket: string; files: { id: string; name: string }[] }) {
  const [error, setError] = useState<string | null>(null);
  if (files.length === 0) {
    return null;
  }
  return (
    <ul className="flex flex-col items-start gap-1" data-testid="files">
      {files.map((file) => (
        <li key={file.id}>
          <button
            type="button"
            className="break-all text-small underline"
            onClick={() => {
              setError(null);
              void adminData(
                adminApi.GET("/admin/v1/tickets/{id}/attachments/{attachment}", {
                  params: { path: { id: ticket, attachment: file.id } },
                }),
              )
                .then((link) => location.assign(link.url))
                .catch((failed: unknown) => setError(problemMessage(failed)));
            }}
          >
            Download {file.name}
          </button>
        </li>
      ))}
      {error && (
        <li role="alert" className="text-small text-danger">
          {error}
        </li>
      )}
    </ul>
  );
}
