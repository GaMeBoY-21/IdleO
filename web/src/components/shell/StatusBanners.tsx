import { useLocation } from "wouter";
import { useServiceStatus } from "@/api/status";
import { Banner } from "@/components/ui/Banner";
import { useAfterFirstScreen } from "@/lib/after-first-screen";
import { formatDateTime } from "@/lib/time";

/**
 * Where a paused service matters: its banner shows only there, so a pause in messages doesn't sit over Billing. Maintenance,
 * and anything not listed, shows everywhere; signing up matters only to someone signed out, who never sees this frame.
 */
const WHERE: Record<string, string[]> = {
  messages: ["/messages", "/sessions/"],
  topups: ["/credit"],
  signups: [],
};

/** Whether a pause belongs on this screen. */
export function pausedHere(flag: string, pathname: string): boolean {
  const places = WHERE[flag];
  return places === undefined || places.some((place) => pathname.startsWith(place));
}

/**
 * What's paused, and maintenance (ADR 0056), in the frame under the header, so it pushes the screen down and never
 * covers it. The words are the server's, with when we expect to be back in the reader's own time; running sessions carry on,
 * so it never says otherwise. Nothing is asked before the first screen has loaded.
 */
export function StatusBanners() {
  return useAfterFirstScreen() ? <Paused /> : null;
}

function Paused() {
  const status = useServiceStatus();
  const [pathname] = useLocation();
  const paused = (status.data?.paused ?? []).filter((item) => pausedHere(item.flag, pathname));
  if (paused.length === 0) {
    return null;
  }
  return (
    <div className="flex flex-col gap-2 px-4 pt-2 md:px-8" aria-label="Service status" role="region">
      {paused.map((item) => (
        <Banner key={item.flag} tone="warning">
          {item.until ? `${item.what}: we expect to be back by ${formatDateTime(item.until)}.` : item.message}
          {item.flag === "maintenance" && <span className="block">Changes wait until we're back.</span>}
        </Banner>
      ))}
    </div>
  );
}
