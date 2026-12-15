import type { Host } from "@/api/hosting";
import { SectionHeader } from "@/components/ui/Headers";
import { Tile } from "@/components/ui/Tile";
import { useNow } from "@/lib/clock";
import { machineState } from "@/lib/hosting";
import { laptopPath } from "@/sites/host/paths";

/**
 * What each laptop needs, if anything (ADR 0058, the Help tab): offline, an update, a self-test to pass, or nothing, in
 * plain words, each opening the laptop.
 */
export function WhatEachNeeds({ machines }: { machines: Host[] | undefined }) {
  const now = useNow("half-minute");
  return (
    <Tile as="section" aria-labelledby="needs-title" className="flex flex-col gap-1 xl:col-span-3 xl:p-8">
      <SectionHeader id="needs-title">Your laptops</SectionHeader>
      {machines && machines.length === 0 ? (
        <p className="text-small text-ink-subtle">No laptop linked yet. Download the app above to add one.</p>
      ) : (
        <ul className="flex flex-col divide-y divide-hairline">
          {(machines ?? []).map((host) => {
            const state = machineState(host, now);
            const need = host.updateRequired
              ? "Its app is older than we support: it updates by itself when the laptop is on and idle."
              : !host.online
                ? "Offline: check the laptop is on, plugged in and the IdleO app is running."
                : host.status !== "active"
                  ? "Waiting for its checks: run its self-test from its page."
                  : "Nothing to do.";
            return (
              <li key={host.id} className="flex min-h-touch flex-wrap items-center gap-x-4 gap-y-1 py-2">
                <a href={laptopPath(host.id)} className="font-semibold underline">
                  {host.name}
                </a>
                <span className="text-small text-ink-subtle">
                  {state.kind === "paused" ? state.detail : state.label}
                </span>
                <span className="text-small">{need}</span>
              </li>
            );
          })}
        </ul>
      )}
    </Tile>
  );
}
