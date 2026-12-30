import type { Session } from "@/api/queries";
import { Banner } from "@/components/ui/Banner";
import { useKeptUploads } from "@/features/upload/keeping";
import type { InputFact } from "@/lib/inputs";

/**
 * While a rented GPU's files are still going up (ADR 0104): how far this tab has got, and that closing it stops the
 * upload. A session whose files are coming from elsewhere says what happens if that stopped.
 */
export function StillUploading({ session, inputs }: { session: Session; inputs: InputFact[] }) {
  const kept = useKeptUploads();
  const mine = Object.values(session.inputs).flatMap((input) => kept.get(input.uploadId ?? "") ?? []);
  if (mine.length === 0) {
    return inputs.some((input) => input.arriving) ? (
      <Banner tone="info" testId="files-still-arriving">
        Your files are still going up. If the tab they were going up from was closed or reloaded, this request
        ends on its own and nothing is charged.
      </Banner>
    ) : null;
  }
  const sent = mine.reduce((sum, each) => sum + each.sentBytes, 0);
  const total = mine.reduce((sum, each) => sum + each.totalBytes, 0);
  const left = Math.max(...mine.map((each) => each.secondsLeft ?? 0));
  const stopped = mine.some((each) => each.phase === "failed");
  return (
    <Banner tone={stopped ? "warning" : "info"} testId="uploading-files">
      <span className="tabular">
        {stopped
          ? "The upload of your files stopped. We're trying again."
          : `Your files are still going up: ${Math.floor((sent / Math.max(1, total)) * 100)}%${
              left > 0 ? ` · about ${Math.ceil(left / 60)} min left` : ""
            }.`}{" "}
        Keep this tab open: closing it stops the upload.
      </span>
    </Banner>
  );
}
