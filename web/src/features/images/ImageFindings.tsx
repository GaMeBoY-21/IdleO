import { AlertTriangle } from "lucide-react";
import { StatusChip } from "@/components/ui/StatusChip";
import { checking, type Image } from "@/api/images";
import { checkLine, IMAGE_STATES, imageSize, shortDigest } from "@/lib/images";

/**
 * What an image's check found, in the server's words (ADR 0042): while it runs, its progress; then ready with what runs
 * and its warnings (never reasons to block), or blocked and why, or not checked and what to do. Shared by Book's "Use my
 * own image" and Account, My images.
 */
export function ImageFindings({
  image,
  vulnerabilitiesHref,
}: {
  image: Image;
  vulnerabilitiesHref?: string;
}) {
  if (checking(image)) {
    return (
      <p role="status" className="text-small" data-state="checking">
        <StatusChip domain="image" state="scanning" label={checkLine(image)} />
      </p>
    );
  }
  const result = image.result;
  return (
    <div className="flex flex-col gap-2 text-small" data-state={image.state}>
      <p className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
        <StatusChip domain="image" state={image.state} label={IMAGE_STATES[image.state]} />
        {image.detail && <span className="min-w-0 text-ink-muted">{image.detail}</span>}
      </p>
      {result && (
        <p className="text-ink-subtle">
          <span className="break-all" translate="no">
            {shortDigest(result.digest)}
          </span>{" "}
          · {imageSize(result.compressedBytes)} · {result.layers} layers
          {result.cudaNeeded ? ` · CUDA ${result.cudaNeeded}` : ""}
          {result.workingDir ? ` · runs in ${result.workingDir}` : ""}
        </p>
      )}
      {result && result.warnings.length > 0 && (
        <ul className="flex flex-col gap-1" aria-label="Warnings">
          {result.warnings.map((warning) => (
            <li key={warning.code + warning.message} className="flex items-start gap-2 text-ink">
              <AlertTriangle aria-hidden="true" className="mt-px size-4 shrink-0" strokeWidth={1.75} />
              <span>
                {warning.message}
                {warning.code === "vulnerabilities" && vulnerabilitiesHref && (
                  <>
                    {" "}
                    <a href={vulnerabilitiesHref} className="underline">
                      See the list
                    </a>
                  </>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
