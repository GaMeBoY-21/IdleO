import { useId } from "react";
import { MonitorCheck, MonitorDown, MousePointerClick } from "lucide-react";
import { useLatestRelease } from "@/api/hosting";
import { HostFlow } from "@/components/shell/HostFlow";
import { Skeleton } from "@/components/ui/Skeleton";
import { Tile } from "@/components/ui/Tile";
import { config } from "@/config";
import { useAfterPaint } from "@/lib/after-first-screen";
import { releaseLine } from "@/lib/hosting";
import { useTitle } from "@/lib/title";
import { HOST_PATHS } from "@/sites/host/paths";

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
  "flex min-h-10 w-full items-center justify-center gap-2 rounded-control bg-volt px-4 text-button text-on-volt pointer-coarse:min-h-touch disabled:opacity-40";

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
  const whyId = useId();
  if (release.isPending) {
    return (
      <div className="flex flex-col gap-2" aria-busy="true" aria-label="Checking for the Windows app">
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
      <div className="flex flex-col gap-2">
        <button type="button" disabled aria-describedby={whyId} className={BUTTON} data-testid="coming-soon">
          Windows app: coming soon
        </button>
        <p id={whyId} className="min-h-5 text-small text-ink-subtle">
          Not released yet.
        </p>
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
  useTitle("Earn with this laptop");
  return (
    <HostFlow back={HOST_PATHS.home} backLabel="Hosting" title="Earn with this laptop" lede={LEDE}>
      <ol aria-label="How it works" className="flex flex-col gap-4">
        {STEPS.map(({ icon: Icon, title, text }, index) => (
          <li key={title}>
            <Tile className="flex items-start gap-4">
              <span
                aria-hidden="true"
                className="flex size-12 shrink-0 items-center justify-center rounded-control bg-surface-2"
              >
                <Icon className="size-6" strokeWidth={1.75} />
              </span>
              <div className="flex min-w-0 flex-col gap-1">
                <p className="text-small text-ink-subtle">Step {index + 1}</p>
                <h2 className="text-card font-semibold">{title}</h2>
                <p className="text-small text-ink-subtle">{text}</p>
              </div>
            </Tile>
          </li>
        ))}
      </ol>
      <Tile className="flex flex-col gap-2">
        <DownloadButton />
        {/* Until the app is signed with a publisher's certificate (docs/runbooks/going-online.md, "The Windows app"). */}
        <p className="text-small text-ink-subtle">
          Windows will say it protected your PC: choose <span className="font-semibold">More info</span>, then{" "}
          <span className="font-semibold">Run anyway</span>. It says so because the app isn&apos;t signed with
          a publisher&apos;s certificate yet.
        </p>
        <p className="text-small text-ink-subtle">
          Windows 10 or 11 · NVIDIA RTX graphics with 8 GB or more · 60 GB free
        </p>
        <p className="text-small text-ink-subtle">
          Have a developer setup? Run <span className="font-semibold">idleo-agent link</span> on the laptop.
        </p>
      </Tile>
    </HostFlow>
  );
}
