import { Link } from "wouter";
import { DataCell, DataRow, DataTable, type Column } from "@/components/ui/DataTable";
import type { Host } from "@/api/hosting";
import { SectionHeader } from "@/components/ui/Headers";
import { useNow } from "@/lib/clock";
import { machineState } from "@/lib/hosting";
import { MIRRORED_FIX } from "@/lib/machine-privacy";
import { laptopPath } from "@/sites/host/paths";

const NOTHING = "Nothing to do.";
const COLUMNS: readonly Column[] = [
  { label: "Laptop", width: "w-1/4" },
  { label: "Status", width: "w-1/4" },
  { label: "What it needs" },
];

/**
 * What each laptop needs, if anything (ADR 0058, the Help tab): offline, an update, a self-test to pass, or nothing, in
 * plain words, each opening the laptop.
 */
export function WhatEachNeeds({ machines }: { machines: Host[] | undefined }) {
  const now = useNow("half-minute");
  return (
    <section aria-labelledby="needs-title" className="flex flex-col gap-2">
      <SectionHeader id="needs-title">Your laptops</SectionHeader>
      {machines && machines.length === 0 ? (
        <p className="text-small text-ink-subtle">No laptop linked yet. Its needs show here once one is.</p>
      ) : (
        <DataTable fixed caption="What each laptop needs" columns={COLUMNS}>
          {(machines ?? []).map((host) => {
            const state = machineState(host, now);
            const need = host.updateRequired
              ? (host.updateNotice ??
                "Its app is older than we support: it updates by itself when the laptop is on and idle.")
              : !host.online
                ? "Offline: check the laptop is on, plugged in and the IdleO app is running."
                : host.mirroredNetwork
                  ? MIRRORED_FIX
                  : host.status !== "active"
                    ? "Waiting for its checks: run its self-test from its page."
                    : NOTHING;
            return (
              <DataRow key={host.id}>
                <DataCell>
                  <Link
                    href={laptopPath(host.id)}
                    className="font-medium text-ink underline-offset-4 hover:underline"
                  >
                    {host.name}
                  </Link>
                </DataCell>
                <DataCell className="text-ink-subtle">
                  {state.kind === "paused" ? state.detail : state.label}
                </DataCell>
                <DataCell className={need === NOTHING ? "text-ink-subtle" : "text-ink"}>{need}</DataCell>
              </DataRow>
            );
          })}
        </DataTable>
      )}
    </section>
  );
}
