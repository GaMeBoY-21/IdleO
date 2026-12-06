import { ArrowLeft } from "lucide-react";
import { PageTitle } from "@/components/ui/Headers";
import { Link } from "wouter";

/**
 * The top of a service's booking screen: back to all services, the
 * service's name in big type, and a line on what you bring and what you get, the template's own.
 */
export function ServiceHeader({ name, description }: { name: string; description: string }) {
  return (
    <div className="flex flex-col gap-2">
      <Link
        href="/book/"
        className="inline-flex min-h-control items-center gap-1 self-start rounded-control text-small text-ink-subtle transition-colors duration-press hover:text-ink pointer-coarse:min-h-touch"
      >
        <ArrowLeft aria-hidden="true" className="size-4" strokeWidth={1.75} />
        All services
      </Link>
      <PageTitle>{name}</PageTitle>
      <p className="max-w-prose text-body text-ink-muted">{description}</p>
    </div>
  );
}
