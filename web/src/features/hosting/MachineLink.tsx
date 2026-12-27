import { ChevronRight } from "lucide-react";
import type { ReactNode } from "react";
import { Link } from "wouter";

/** A card that opens another screen about the machine: Price and limits, Sessions it ran. */
export function MachineLink({ href, title, detail }: { href: string; title: string; detail: ReactNode }) {
  return (
    <Link href={href} className="tile-motion flex w-full items-center gap-4 bg-surface-1 px-4 py-2">
      <span className="flex min-w-0 flex-1 flex-col ">
        <span className="text-body font-medium">{title}</span>
        <span className="text-small text-ink-subtle tabular">{detail}</span>
      </span>
      <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-ink-subtle" strokeWidth={1.75} />
    </Link>
  );
}
