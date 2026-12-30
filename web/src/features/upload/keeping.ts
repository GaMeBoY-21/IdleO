import { useSyncExternalStore } from "react";
import { ApiError } from "@/api/errors";
import type { Upload, UploadProgress } from "./upload";

/**
 * The uploads a rented GPU is waiting for (ADR 0104): they go on in this tab after the booking screen is left, leaving
 * or closing the tab asks first, and one that stops (the connection dropped) is tried again every few seconds.
 */
const TRY_AGAIN_MS = 10_000;

let kept: ReadonlyMap<string, UploadProgress> = new Map();
const watchers = new Set<() => void>();
const warn = (event: BeforeUnloadEvent) => event.preventDefault();

function set(id: string, progress: UploadProgress | null) {
  const next = new Map(kept);
  if (progress) {
    next.set(id, progress);
  } else {
    next.delete(id);
  }
  kept = next;
  if (kept.size > 0) {
    window.addEventListener("beforeunload", warn);
  } else {
    window.removeEventListener("beforeunload", warn);
  }
  watchers.forEach((watcher) => watcher());
}

/** The server refused it for good: the upload was deleted or expired, so there's nothing to carry on. */
const refused = (error: unknown) => error instanceof ApiError && error.status < 500 && error.status !== 429;

export function keepUpload(upload: Upload): void {
  let trying = false;
  upload.watch((progress) => {
    const id = progress.uploadId;
    if (id === null) {
      return;
    }
    if (progress.phase === "ready" || progress.phase === "cancelled" || refused(progress.error)) {
      set(id, null);
      return;
    }
    set(id, progress);
    if (progress.phase === "failed" && !trying) {
      trying = true;
      setTimeout(() => {
        trying = false;
        // Failing again is heard here again.
        upload.start().catch(() => undefined);
      }, TRY_AGAIN_MS);
    }
  });
}

const subscribe = (watcher: () => void) => {
  watchers.add(watcher);
  return () => void watchers.delete(watcher);
};

/** How this tab's uploads still going stand, by upload id. */
export const useKeptUploads = () => useSyncExternalStore(subscribe, () => kept);
