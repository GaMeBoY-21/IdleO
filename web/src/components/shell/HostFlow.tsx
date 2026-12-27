import type { ReactNode } from "react";
import { PageHeader, PageTitle } from "@/components/ui/Headers";
import { cn } from "@/lib/cn";
import { useWide } from "@/lib/media";
import { FlowHeader } from "./AppShell";
import { FIT_FRAME } from "./Layout";

/**
 * The frame of a screen about one laptop, or about adding one. On a phone a full-screen flow with its back button, as
 * the session screen is. From 768 px a page like any other: the way up, its title with a line about it and its action at the
 * end, then its content across the page.
 */
export function HostFlow({
  back,
  backLabel,
  summary,
  title,
  lede,
  action,
  children,
  className,
}: {
  back: string;
  backLabel: string;
  /** On a phone, in place of the title: the laptop's own card, which holds the title. */
  summary?: ReactNode;
  /** The screen's heading; a laptop's own screen names it for the way up's last step. */
  title: string;
  lede?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  const wide = useWide();
  if (wide) {
    return (
      <div className={cn(FIT_FRAME, "flex flex-col gap-6", className)}>
        <div className="flex flex-col gap-1">
          <PageHeader title={title} trail={[{ href: back, label: backLabel }]} action={action} />
          {lede && <div className="max-w-form text-small text-ink-subtle">{lede}</div>}
        </div>
        {children}
      </div>
    );
  }
  return (
    <div className="flex flex-1 flex-col">
      <FlowHeader back={back} title={backLabel} />
      <div className="mx-auto flex w-full max-w-card flex-1 flex-col gap-4 px-4 pt-1 pb-8">
        {summary ?? <PageTitle variant="panel">{title}</PageTitle>}
        {children}
      </div>
    </div>
  );
}
