import { SWITCH_KNOB, SWITCH_TRACK } from "@/components/ui/Inputs";
import { Lock } from "lucide-react";
import { useId } from "react";
import { useSaveNotifications, type NotificationItem } from "@/api/account";
import { Banner } from "@/components/ui/Banner";
import { DataCell, DataGroup, DataRow, DataTable } from "@/components/ui/DataTable";
import { cn } from "@/lib/cn";
import { problemMessage } from "@/lib/problems";

type Channel = "email" | "inApp";

const CHANNELS: { channel: Channel; label: string }[] = [
  { channel: "email", label: "Email" },
  { channel: "inApp", label: "In the app" },
];

/** Which topic each kind is under, so the table reads by subject; a kind not listed here is under Other. */
const TOPICS: { name: string; kinds: string[] }[] = [
  {
    name: "Sessions",
    kinds: [
      "session-completed",
      "session-failed",
      "stopped-for-credit",
      "no-host-free",
      "host-lost",
      "outputs-expiring",
      "rating-reminder",
    ],
  },
  { name: "Money", kinds: ["low-credit", "top-up-confirmed", "report-answered", "payout"] },
  { name: "Hosts", kinds: ["machine-offline", "agent-update-needed", "weekly-earnings"] },
  { name: "Messages", kinds: ["messages"] },
  { name: "Account", kinds: ["new-device-sign-in", "ways-in-changed", "image-blocked", "account-and-data"] },
];

function byTopic(items: NotificationItem[]): { name: string; items: NotificationItem[] }[] {
  const known = new Set(TOPICS.flatMap((topic) => topic.kinds));
  return [
    ...TOPICS.map((topic) => ({
      name: topic.name,
      items: topic.kinds.flatMap((kind) => items.filter((item) => item.kind === kind)),
    })),
    { name: "Other", items: items.filter((item) => !known.has(item.kind)) },
  ].filter((topic) => topic.items.length > 0);
}

/**
 * What the person is told about (web/DESIGN.md "Account"): a table by topic (Sessions, Money, Hosts, Account), one
 * switch each for email and for the app. The kinds about money and safety are locked on, which one line above the table
 * says once; each locked row carries the lock and its own reason. A switch moves only when the server has saved it
 * (never optimistically); until then every switch waits, and says so: a locked switch is described by its reason, and a
 * waiting one by the "Saving…" line.
 */
export function NotificationChoices({ items }: { items: NotificationItem[] }) {
  const save = useSaveNotifications();
  const ids = useId();
  const savingId = `${ids}-saving`;

  const change = (kind: string, channel: Channel, on: boolean) => {
    save.mutate(items.map((item) => (item.kind === kind ? { ...item, [channel]: on } : item)));
  };

  return (
    <div className="flex flex-col gap-2">
      {items.some((item) => item.locked) && (
        <p className="flex items-center gap-2 text-small text-ink-subtle">
          <Lock aria-hidden="true" className="size-3.5 shrink-0" strokeWidth={2} />
          Locked ones are about your money or your safety, so they always stay on.
        </p>
      )}
      <DataTable
        caption="Notifications, by topic"
        className={cn(save.isPending && "opacity-60")}
        columns={[{ label: "Notification" }, ...CHANNELS.map(({ label }) => ({ label, numeric: true }))]}
      >
        {byTopic(items).flatMap((topic) => [
          <DataGroup key={topic.name} label={topic.name} span={3} />,
          ...topic.items.map((item) => (
            <DataRow key={item.kind}>
              <DataCell className="text-ink">
                <span className="flex flex-wrap items-center gap-x-2">
                  {item.title}
                  {item.locked && (
                    <span
                      id={`${ids}-${item.kind}-locked`}
                      className="flex items-center gap-1 text-caption text-ink-subtle"
                    >
                      <Lock aria-hidden="true" className="size-3.5 shrink-0" strokeWidth={2} />
                      <span className="sr-only">Locked on: </span>
                      {item.lockedReason}
                    </span>
                  )}
                </span>
              </DataCell>
              {CHANNELS.map(({ channel }) => (
                <DataCell key={channel} numeric className="w-20">
                  <span className="inline-flex">
                    <SwitchBox
                      label={channel === "email" ? `${item.title}: email` : `${item.title}: in the app`}
                      testId={`${item.kind}-${channel}`}
                      checked={item[channel]}
                      locked={item.locked}
                      disabled={save.isPending}
                      describedBy={
                        item.locked ? `${ids}-${item.kind}-locked` : save.isPending ? savingId : undefined
                      }
                      onChange={(on) => change(item.kind, channel, on)}
                    />
                  </span>
                </DataCell>
              ))}
            </DataRow>
          )),
        ])}
      </DataTable>
      <div
        id={savingId}
        className="min-h-4.5 text-caption text-ink-subtle"
        aria-live="polite"
        data-testid="save-state"
        data-state={save.isPending ? "saving" : save.isSuccess ? "saved" : undefined}
      >
        {save.isPending ? "Saving…" : save.isSuccess ? "Saved." : ""}
      </div>
      {save.isError && <Banner tone="danger">{problemMessage(save.error)}</Banner>}
    </div>
  );
}

/** A switch with no visible label of its own, since its row names it; a locked one is on, and can't be moved. */
function SwitchBox({
  label,
  testId,
  checked,
  locked,
  disabled,
  describedBy,
  onChange,
}: {
  label: string;
  testId: string;
  checked: boolean;
  locked: boolean;
  disabled: boolean;
  /** What says why it can't be moved: its lock's reason, or the save it waits for. */
  describedBy: string | undefined;
  onChange: (on: boolean) => void;
}) {
  return (
    <span className="flex min-h-touch items-center justify-center">
      <span className="relative inline-flex items-center">
        <input
          type="checkbox"
          role="switch"
          aria-label={label}
          aria-describedby={describedBy}
          data-testid={testId}
          checked={checked}
          disabled={locked || disabled}
          onChange={(event) => onChange(event.target.checked)}
          className={SWITCH_TRACK}
        />
        <span aria-hidden="true" className={cn(SWITCH_KNOB, locked && "opacity-60")} />
      </span>
    </span>
  );
}
