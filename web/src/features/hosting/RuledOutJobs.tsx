import { useQuery } from "@tanstack/react-query";
import { api, data } from "@/api/client";
import type { components } from "@/api/schema.gen";
import { SectionHeader } from "@/components/ui/Headers";
import { ErrorState } from "@/components/ui/States";
import { Tile } from "@/components/ui/Tile";
import { gigabytes } from "@/lib/gpu";

type RuledOut = components["schemas"]["LaptopJobRuledOut"];

/** What keeps a job off this laptop, and what would change that. */
export function ruledOutWords(job: RuledOut): string {
  const needed = gigabytes(job.neededMb);
  switch (job.reason) {
    case "memory":
      return job.raiseShareWouldDo
        ? `It needs ${needed} of memory: let jobs use more of this laptop's memory, in the IdleO app.`
        : `It needs ${needed} of memory. Windows gives the side jobs run in half of a laptop's memory, so this takes a laptop with 16 GB or more.`;
    case "disk":
      return job.raiseDiskLimitToGb == null
        ? `It needs ${needed} of free disk: free up space on this laptop.`
        : `It needs ${needed} of free disk: set the disk limit in the IdleO app to ${job.raiseDiskLimitToGb} GB, or free up space.`;
    case "gpu-memory":
      return `It needs a card with ${needed} of memory.`;
    case "driver":
      return "It needs a newer NVIDIA driver.";
    default:
      return "It needs a newer IdleO app.";
  }
}

/** The jobs this laptop can't take (nothing is shown when it can take them all), so no owner waits for one in vain. */
export function RuledOutJobs({ hostId }: { hostId: string }) {
  const jobs = useQuery({
    queryKey: ["host", hostId, "jobs"],
    queryFn: () => data(api.GET("/v1/hosts/{hostId}/jobs", { params: { path: { hostId } } })),
  });
  if (jobs.isError && !jobs.data) {
    return (
      <ErrorState
        error={jobs.error}
        what="which jobs it can take"
        onRetry={() => void jobs.refetch()}
        retrying={jobs.isFetching}
      />
    );
  }
  if (!jobs.data || jobs.data.ruledOut.length === 0) {
    return null;
  }
  return (
    <Tile as="div" className="flex flex-col gap-2" data-testid="ruled-out-jobs">
      <SectionHeader>Jobs it can't take</SectionHeader>
      <ul className="flex flex-col gap-2 text-small">
        {jobs.data.ruledOut.map((job) => (
          <li key={`${job.job}-${job.reason}`} data-state={job.reason}>
            <span className="font-medium text-ink">{job.job}</span>
            <span className="block text-ink-subtle">{ruledOutWords(job)}</span>
          </li>
        ))}
      </ul>
    </Tile>
  );
}
