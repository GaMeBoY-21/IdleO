import { KeyValueList } from "@/components/ui/KeyValues";
import { SectionHeader } from "@/components/ui/Headers";
import { MonitorCheck, MonitorDown, MousePointerClick } from "lucide-react";
import { useLatestRelease } from "@/api/hosting";
import { HostFlow } from "@/components/shell/HostFlow";
import { Skeleton } from "@/components/ui/Skeleton";
import { config } from "@/config";
import { useAfterPaint } from "@/lib/after-first-screen";
import { HOST_CARD, HOST_WINDOWS } from "@/lib/host-needs";
import { releaseLine } from "@/lib/hosting";
import { useTitle } from "@/lib/title";
import { HOST_PATHS } from "@/sites/host/paths";
import { SmallerCards } from "./SmallerCards";

const LEDE = "One download, one approval, then it earns. No terminal.";

const STEPS = [
  {
    icon: MonitorDown,
    title: "Download the IdleO app for Windows",
    text: "One file, opened from your browser's download bar.",
  },
  {
    icon: MonitorCheck,
    title: "Open it: it sets everything up",
    text: "It checks your laptop and sets up the sandbox jobs run in.",
  },
  {
    icon: MousePointerClick,
    title: "Approve the link in your browser",
    text: "The app opens a link here. Check it's your laptop, confirm the price, press Approve.",
  },
] as const;

const BUTTON =
  "flex min-h-10 w-full max-w-sm items-center justify-center gap-2 rounded-control bg-volt px-4 text-button text-on-volt pointer-coarse:min-h-touch disabled:opacity-40";

/**
 * The main button (ADR 0034): Download for Windows, with the release's version and size, once the API says there is
 * one; "Windows app: coming soon" while there isn't, never a download that isn't there. Every state is the button's
 * height and one line under it, so nothing moves when the answer comes.
 */
export function DownloadButton() {
  // The page paints with the button's skeleton first; the answer is asked for after that paint, so the request is not
  // on the way to the page's largest paint (Lighthouse counts each round trip before it).
  const painted = useAfterPaint();
  const release = useLatestRelease(painted);
  if (release.isPending) {
    return (
      <div
        role="status"
        className="flex flex-col gap-2"
        aria-busy="true"
        aria-label="Checking for the Windows app"
      >
        <Skeleton className="h-10 pointer-coarse:h-touch w-full" />
        <Skeleton className="h-5 w-32" />
      </div>
    );
  }
  if (release.isError) {
    return (
      <div className="flex flex-col gap-2">
        <button type="button" className={BUTTON} onClick={() => void release.refetch()}>
          Couldn&apos;t check for the Windows app · Try again
        </button>
        <p className="min-h-5 text-small text-ink-subtle">Check you&apos;re online, then try again.</p>
      </div>
    );
  }
  if (release.data === null) {
    return (
      <div className="flex flex-col gap-2" data-testid="coming-soon">
        <p className="min-h-10 content-end text-body font-medium pointer-coarse:min-h-touch">
          Windows app: coming soon
        </p>
        <p className="min-h-5 text-small text-ink-subtle">There&apos;s nothing to download yet.</p>
      </div>
    );
  }
  return (
    <div className="flex flex-col gap-2">
      <a href={`${config.apiUrl}/v1/agent-releases/latest/setup`} className={BUTTON}>
        <MonitorDown className="size-5" strokeWidth={2} aria-hidden="true" />
        Download for Windows
      </a>
      <p className="min-h-5 text-small text-ink-subtle tabular" data-testid="release-line">
        {releaseLine(release.data)}
      </p>
    </div>
  );
}

/**
 * Add a machine: one download and one Approve, never a code to copy. Three
 * short steps, the main button, and what a laptop needs. A developer links a machine from its terminal with
 * `idleo-agent link`, which opens the approval page by itself.
 */
export function AddMachine() {
  useTitle("Add a laptop");
  return (
    <HostFlow back={HOST_PATHS.laptops} backLabel="Laptops" title="Add a laptop" lede={LEDE}>
      <div className="grid grid-cols-1 items-start gap-4 xl:cols-book xl:gap-8">
        <ol aria-label="How it works" className="stack" data-testid="steps">
          {STEPS.map(({ icon: Icon, title, text }, index) => (
            <li key={title} className="flex items-start gap-4 p-4">
              <Icon aria-hidden="true" className="mt-px size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
              <div className="flex min-w-0 flex-col gap-1">
                <h2 className="text-body font-medium">
                  <span className="text-ink-subtle">Step {index + 1}: </span>
                  {title}
                </h2>
                <p className="text-small text-ink-subtle">{text}</p>
                {index === 0 && (
                  <div className="pt-2">
                    <DownloadButton />
                  </div>
                )}
                {/* Until the app is signed with a publisher's certificate (docs/runbooks/going-online.md, "The Windows app"). */}
                {index === 1 && (
                  <p className="max-w-prose text-small text-ink-subtle">
                    Windows will say it protected your PC, because the app isn&apos;t signed with a
                    publisher&apos;s certificate yet. Check the file first: its SHA-256 (
                    <code className="text-ink">Get-FileHash</code> in PowerShell) must match the one on{" "}
                    <a href={`${config.siteUrl}/releases/`} className="text-ink underline">
                      our releases page
                    </a>
                    . Then choose <span className="font-semibold text-ink">More info</span> and{" "}
                    <span className="font-semibold text-ink">Run anyway</span>.
                  </p>
                )}
              </div>
            </li>
          ))}
        </ol>
        <section aria-labelledby="needs-title" className="flex flex-col gap-2">
          <SectionHeader id="needs-title">What the laptop needs</SectionHeader>
          <KeyValueList
            layout="split"
            divided
            items={[
              ["System", HOST_WINDOWS],
              ["Graphics", HOST_CARD],
              ["Disk", "At least 60 GB free"],
            ]}
          />
          <SmallerCards />
          <p className="pt-2 text-small text-ink-subtle">
            Have a developer setup? Run <code className="text-ink">idleo-agent link</code> on the laptop.
          </p>
        </section>
      </div>
    </HostFlow>
  );
}
