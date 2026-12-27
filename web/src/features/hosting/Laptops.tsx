import { useHosts } from "@/api/hosting";
import { PageHeader } from "@/components/ui/Headers";
import { Page } from "@/components/shell/AppShell";
import { FIT_FRAME } from "@/components/shell/Layout";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { cn } from "@/lib/cn";
import { useWide } from "@/lib/media";
import { useTitle } from "@/lib/title";
import { AddLink, Pitch } from "./Hosting";
import { AddButton, LaptopPitch } from "./laptop/LaptopHosting";
import { LaptopTable, LaptopTableSkeleton } from "./laptop/LaptopTable";
import { useAfterPaint } from "@/lib/after-first-screen";
import { OutlookStrip } from "./laptop/HomeCards";
import { MachineCards, MachineCardsSkeleton } from "./MachineRow";

/**
 * The host site's Laptops tab (ADR 0058): every laptop with its state, GPU, price and what it's doing, each opening its
 * own screen, and Add a laptop. With none, what hosting is and the one step to start.
 */
export function Laptops() {
  useTitle("Laptops");
  const hosts = useHosts();
  const machines = hosts.data?.hosts;
  const since = staleSince(hosts);
  const wide = useWide();
  const painted = useAfterPaint();

  if (machines?.length === 0) {
    return wide ? (
      <LaptopPitch title="Laptops" />
    ) : (
      <Page title="Laptops">
        <Pitch />
      </Page>
    );
  }
  const failed = hosts.isError && (
    <ErrorState
      error={hosts.error}
      what="your laptops"
      onRetry={() => void hosts.refetch()}
      retrying={hosts.isFetching}
    />
  );
  if (wide) {
    return (
      <div className={cn(FIT_FRAME, "flex flex-col gap-6")}>
        <PageHeader title="Laptops" action={<AddButton />} />
        {since !== null && <StaleNotice updatedAt={since} />}
        {failed ||
          (machines ? <LaptopTable machines={machines} enabled={painted} /> : <LaptopTableSkeleton />)}
        {!hosts.isError && machines && <OutlookStrip host={machines[0]} enabled={painted} payouts={false} />}
      </div>
    );
  }
  return (
    <Page title="Laptops">
      {since !== null && <StaleNotice updatedAt={since} />}
      {failed || (machines ? <MachineCards hosts={machines} /> : <MachineCardsSkeleton />)}
      {machines && <AddLink />}
    </Page>
  );
}
