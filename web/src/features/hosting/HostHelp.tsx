import { ChevronRight } from "lucide-react";
import { Link } from "wouter";
import { SectionHeader } from "@/components/ui/Headers";
import { itemsOf, useInbox } from "@/api/inbox";
import { Page } from "@/components/shell/AppShell";
import { AppLink } from "@/components/ui/AppLink";
import { Tile } from "@/components/ui/Tile";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { RelativeTime } from "@/components/ui/Time";
import { useAfterPaint } from "@/lib/after-first-screen";
import { siteLink } from "@/lib/site-links";
import { useTitle } from "@/lib/title";
import { useWide } from "@/lib/media";
import { HOST_QUESTIONS } from "@/site/host-questions";
import { HELP_VIRTUALIZATION } from "@/site/paths";
import { useHosts } from "@/api/hosting";
import { DownloadButton } from "./AddMachine";
import { WhatEachNeeds } from "./laptop/WhatEachNeeds";

const ROW =
  "flex min-h-10 items-center gap-2 py-2 text-small underline-offset-4 hover:underline pointer-coarse:min-h-touch";

/** What a host most often needs to fix, each to the page that explains it. */
const TROUBLES = [
  { href: siteLink(`${HELP_VIRTUALIZATION}other/`), label: "The app says virtualization is off" },
  { href: siteLink("/docs/hosting/"), label: "The host guide: what runs, what it costs you, what you earn" },
  { href: "/account/help/", label: "Write to us, and read our answers" },
] as const;

/** The questions hosts ask first, the earn page's own list, each opening in place. */
function Questions() {
  return (
    <section aria-labelledby="questions-title" className="flex flex-col gap-2">
      <SectionHeader id="questions-title">Questions hosts ask</SectionHeader>
      <div className="flex flex-col divide-y divide-hairline border-y border-hairline">
        {HOST_QUESTIONS.map((item) => (
          <details key={item.question}>
            <summary className="min-h-10 cursor-pointer content-center text-small font-medium pointer-coarse:min-h-touch">
              {item.question}
            </summary>
            <p className="max-w-prose pb-4 text-small text-ink-subtle">{item.answer}</p>
          </details>
        ))}
      </div>
    </section>
  );
}

/**
 * The host site's Help tab (ADR 0058): the Windows app's download, what to do when something's wrong, and the latest
 * notices. Writing to us is the account's Help, as on the renter app.
 */
export function HostHelp() {
  useTitle("Help");
  const painted = useAfterPaint();
  const inbox = useInbox(painted);
  const hosts = useHosts(painted);
  const latest = itemsOf(inbox.data).slice(0, 3);
  const wide = useWide();
  const app = (
    <Tile as="section" aria-labelledby="app-title" className="flex flex-col gap-2">
      <SectionHeader id="app-title">The Windows app</SectionHeader>
      <p className="text-small text-ink-subtle">
        It runs renters&apos; jobs in a sealed sandbox, pauses the moment you use the laptop, and updates by
        itself.
      </p>
      <DownloadButton />
    </Tile>
  );
  const troubles = (
    <section aria-labelledby="trouble-title" className="flex flex-col gap-2">
      <SectionHeader id="trouble-title">When something&apos;s wrong</SectionHeader>
      <ul className="flex flex-col divide-y divide-hairline border-y border-hairline">
        {TROUBLES.map((trouble) => (
          <li key={trouble.href}>
            <AppLink href={trouble.href} className={ROW}>
              <span className="flex-1">{trouble.label}</span>
              <ChevronRight aria-hidden="true" className="size-4 text-ink-subtle" strokeWidth={1.75} />
            </AppLink>
          </li>
        ))}
      </ul>
    </section>
  );
  const notices = (
    <section aria-labelledby="notices-title" className="flex flex-col gap-2">
      <SectionHeader
        id="notices-title"
        action={
          <Link href="/notifications/" className="text-small font-medium underline-offset-4 hover:underline">
            All notices
          </Link>
        }
      >
        Notices
      </SectionHeader>
      {inbox.data ? (
        latest.length === 0 ? (
          <p className="min-h-touch content-center text-small text-ink-subtle">Nothing new.</p>
        ) : (
          <ul className="flex flex-col divide-y divide-hairline border-y border-hairline">
            {latest.map((item) => (
              <li key={item.id}>
                <AppLink href={item.link} site={item.site} className={ROW}>
                  <span className="min-w-0 flex-1 truncate" title={item.title}>
                    {item.title}
                  </span>
                  <RelativeTime value={item.createdAt} className="shrink-0 text-small text-ink-subtle" />
                </AppLink>
              </li>
            ))}
          </ul>
        )
      ) : (
        <div role="status" aria-label="Loading your notices" className="flex flex-col gap-2 py-4">
          <SkeletonLine size="body" width="w-3/4" />
          <SkeletonLine size="body" width="w-1/2" />
        </div>
      )}
    </section>
  );
  if (!wide) {
    return (
      <Page title="Help">
        {troubles}
        <Questions />
        {app}
        {notices}
        <WhatEachNeeds machines={hosts.data?.hosts} />
      </Page>
    );
  }
  // What to do at the start, the app and what's new beside it; the laptops' list is as long as they are, so it's last.
  return (
    <Page title="Help">
      <div className="grid grid-cols-1 items-start gap-8 xl:cols-ended xl:gap-10">
        <div className="flex min-w-0 flex-col gap-8">
          {troubles}
          <Questions />
          <WhatEachNeeds machines={hosts.data?.hosts} />
        </div>
        <div className="flex min-w-0 flex-col gap-8">
          {app}
          {notices}
        </div>
      </div>
    </Page>
  );
}
