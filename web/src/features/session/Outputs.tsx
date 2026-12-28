import { Check, Download } from "lucide-react";
import type { MouseEvent, ReactNode } from "react";
import { SectionHeader } from "@/components/ui/Headers";
import { useOutputs, type Session } from "@/api/queries";
import { CheckpointFacts, lastCheckpoint } from "./Checkpoints";
import { buttonClasses } from "@/components/ui/Button";
import { Tile, TileLabel } from "@/components/ui/Tile";
import { Skeleton } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { formatBytes } from "@/lib/bytes";
import { cn } from "@/lib/cn";

/**
 * "Last checkpoint saved 2 min ago": when its newest complete checkpoint was saved, in a tile of its own, one line that's
 * always there, so one arriving moves nothing. The line doesn't count them: a number that grows a digit would move
 * the time after it.
 */
export function CheckpointTile({ session }: { session: Session }) {
  const last = lastCheckpoint(session);
  return (
    <Tile className="flex flex-col gap-1">
      <TileLabel>Checkpoints</TileLabel>
      <p className="flex items-start gap-2 text-small">
        <Check
          aria-hidden="true"
          className={cn("mt-1 size-4 shrink-0", last ? "text-live" : "text-ink-subtle")}
          strokeWidth={2.5}
        />
        {last ? (
          <span className="min-w-0 flex-1 font-semibold">
            Last checkpoint saved <RelativeTime value={last.completedAt} />
          </span>
        ) : (
          <span className="min-w-0 flex-1 text-ink-subtle">No checkpoint saved yet</span>
        )}
      </p>
      <CheckpointFacts session={session} />
    </Tile>
  );
}

/** How long a download link lasts (ADR 0016), less a minute in hand. */
const LINK_LIFE_MS = 14 * 60_000;

/** An ended session's outputs, a link renewed first when it's older than its life. */
function useFreshOutputs(id: string) {
  const outputs = useOutputs(id, true);
  const open = async (event: MouseEvent<HTMLAnchorElement>, path: string) => {
    if (Date.now() - outputs.dataUpdatedAt < LINK_LIFE_MS) {
      return;
    }
    event.preventDefault();
    const fresh = await outputs.refetch();
    const url = fresh.data?.files.find((file) => file.path === path)?.url;
    if (url) {
      const link = document.createElement("a");
      link.href = url;
      link.download = path.split("/").pop() ?? path;
      link.click();
    }
  };
  /** Every file, one after another (browsers refuse a burst), each from a link renewed when it is older than its life. */
  const all = async () => {
    const fresh =
      Date.now() - outputs.dataUpdatedAt < LINK_LIFE_MS ? outputs.data : (await outputs.refetch()).data;
    for (const file of fresh?.files ?? []) {
      const link = document.createElement("a");
      link.href = file.url;
      link.download = file.path.split("/").pop() ?? file.path;
      link.click();
      await new Promise((resolve) => setTimeout(resolve, 250));
    }
  };
  return { outputs, open, all };
}

/**
 * How a session's outputs are shown: its job finished, so they're all there; or it was stopped or failed, so they're what
 * there was time to save (ADR 0091), and beside a primary "Try again" their download is a quieter one.
 */
export type OutputsOf = "finished" | "stopped" | "failed";

/**
 * The done screen's one primary action, in the outputs' heading: "Download outputs", the file itself, when
 * there's one; "Download all", every file in turn, when there are several (each is also a row under it).
 */
export function DownloadOutputs({ id, of }: { id: string; of: OutputsOf }) {
  const look = buttonClasses(of === "failed" ? "secondary" : "primary");
  const { outputs, open, all } = useFreshOutputs(id);
  const files = outputs.data?.files ?? [];
  const only = files.length === 1 ? files[0] : undefined;
  if (files.length === 0) {
    return null;
  }
  return only ? (
    <a href={only.url} download onClick={(event) => void open(event, only.path)} className={look}>
      <Download aria-hidden="true" className="size-4" strokeWidth={1.75} />
      Download outputs
    </a>
  ) : (
    <button type="button" onClick={() => void all()} className={look} data-testid="download-all">
      <Download aria-hidden="true" className="size-4" strokeWidth={1.75} />
      Download all
    </button>
  );
}

/**
 * The outputs: a row each with its size and a download. `children` is what comes under them on a laptop, drawn once they're
 * in, so a long list never pushes it down.
 */
export function Outputs({ id, of, children }: { id: string; of: OutputsOf; children?: ReactNode }) {
  const { outputs, open } = useFreshOutputs(id);
  return (
    <>
      <Tile as="section" aria-labelledby="outputs-title" id="outputs" className="flex flex-col gap-2">
        <SectionHeader
          id="outputs-title"
          className="pointer-coarse:min-h-touch"
          action={<DownloadOutputs id={id} of={of} />}
        >
          {outputs.data?.checkpoint ? "Last checkpoint" : "Outputs"}
        </SectionHeader>
        {outputs.data ? (
          outputs.data.files.length === 0 ? (
            <EmptyState title={outputs.data.checkpoint ? "No checkpoint" : "No outputs"}>
              {outputs.data.checkpoint
                ? "This session hadn't saved a checkpoint."
                : of === "finished"
                  ? "This session finished without saving any outputs."
                  : "Nothing was saved from this session's outputs folder."}
            </EmptyState>
          ) : (
            <>
              <ul className="flex flex-col divide-y divide-hairline border-y border-hairline">
                {outputs.data.files.map((file) => (
                  <li key={file.path}>
                    <a
                      href={file.url}
                      download
                      onClick={(event) => void open(event, file.path)}
                      className="flex min-h-10 items-center gap-4 hover:underline pointer-coarse:min-h-touch"
                    >
                      <span className="min-w-0 flex-1 text-body break-all" translate="no">
                        {file.path}
                      </span>
                      <span className="text-small text-ink-subtle tabular">
                        {formatBytes(file.sizeBytes)}
                      </span>
                      <Download
                        aria-hidden="true"
                        className="size-4 shrink-0 text-ink-subtle"
                        strokeWidth={1.75}
                      />
                    </a>
                  </li>
                ))}
              </ul>
              {outputs.data.checkpoint ? (
                <p className="text-small text-ink-subtle">Checkpoints are kept for 7 days.</p>
              ) : (
                <p className="text-small text-ink-subtle">
                  {of !== "finished" &&
                    "This is what there was time to save when it ended, so files may be missing or unfinished. "}
                  Outputs are kept for 30 days.
                </p>
              )}
            </>
          )
        ) : outputs.isError ? (
          <ErrorState
            error={outputs.error}
            what="the outputs"
            onRetry={() => void outputs.refetch()}
            retrying={outputs.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading the outputs">
            <Skeleton className="h-10 w-full" />
          </div>
        )}
      </Tile>
      {(outputs.data || outputs.isError) && children}
    </>
  );
}
