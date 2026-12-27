import { ArrowLeft } from "lucide-react";
import { Link } from "wouter";
import { PageTitle } from "@/components/ui/Headers";
import { gpusHref, type ToRun } from "@/lib/gpu-links";

/** The top of renting a GPU: back to the GPUs that can run this, and the GPU's name. */
export function RentHeader({ title, toRun }: { title: string; toRun: ToRun }) {
  return (
    <div className="flex flex-col gap-2">
      <Link
        href={gpusHref(toRun)}
        className="inline-flex min-h-control items-center gap-1 self-start rounded-control text-small text-ink-subtle transition-colors duration-press hover:text-ink pointer-coarse:min-h-touch"
      >
        <ArrowLeft aria-hidden="true" className="size-4 rtl:-scale-x-100" strokeWidth={1.75} />
        All GPUs
      </Link>
      <PageTitle>{title}</PageTitle>
    </div>
  );
}
