import type { Session } from "@/api/queries";
import { RelativeTime } from "@/components/ui/Time";
import { formatBytes } from "@/lib/bytes";
import { gigabytes, gpuName } from "@/lib/gpu";

/** What the job does if its laptop is lost (ADR 0095), in a line. */
const KINDS: Record<Session["jobKind"], string> = {
  resumable: "Resumable: carries on from its last checkpoint",
  restartable: "Restartable: starts again if nothing is saved",
  not_repeatable: "Not repeatable: never started again",
  ends_if_lost: "Ends if its laptop is lost before it saves",
};

/** The newest checkpoint the job could carry on from. */
export const lastCheckpoint = (session: Session) =>
  session.checkpoints.filter((checkpoint) => !checkpoint.setAside).at(-1);

/** How many of a session's checkpoints are listed, newest first. */
const SHOWN = 5;

/** A checkpoint's facts as words, leaving out what nobody said. */
function facts(checkpoint: Session["checkpoints"][number]): string[] {
  const { step, sizeBytes, gpuModel, gpuVramMb, driverVersion, cudaVersion, image, frameworks } = checkpoint;
  return [
    step == null ? null : `step ${step}`,
    sizeBytes == null ? null : formatBytes(sizeBytes),
    gpuModel == null ? null : gpuName(gpuModel),
    gpuVramMb == null ? null : gigabytes(gpuVramMb),
    driverVersion == null ? null : `driver ${driverVersion}`,
    cudaVersion == null ? null : `CUDA ${cudaVersion}`,
    image == null ? null : `image ${image.slice(image.indexOf("@") + 1).slice(0, 19)}`,
    ...Object.entries(frameworks).map(([name, version]) => `${name} ${version}`),
  ].filter((fact) => fact !== null);
}

/** The job's kind, and, once it has saved, what each checkpoint was saved with: one line until it's opened. */
export function CheckpointFacts({ session }: { session: Session }) {
  const kind = KINDS[session.jobKind];
  if (session.checkpoints.length === 0) {
    return (
      <p className="text-small text-ink-subtle" data-testid="job-kind">
        {kind}
      </p>
    );
  }
  return (
    <details className="text-small text-ink-subtle" data-testid="checkpoint-facts">
      <summary className="cursor-pointer" data-testid="job-kind">
        {kind}
      </summary>
      <ul className="mt-2 flex flex-col gap-2">
        {session.checkpoints
          .slice(-SHOWN)
          .reverse()
          .map((checkpoint) => (
            <li key={`${checkpoint.attempt}-${checkpoint.seq}`}>
              <span className="font-semibold text-ink">
                Checkpoint {checkpoint.seq}, try {checkpoint.attempt}
              </span>{" "}
              <RelativeTime value={checkpoint.completedAt} />
              {checkpoint.setAside && " · set aside: a later try carries on from the one before"}
              <span className="block break-words">{facts(checkpoint).join(" · ")}</span>
            </li>
          ))}
      </ul>
    </details>
  );
}
