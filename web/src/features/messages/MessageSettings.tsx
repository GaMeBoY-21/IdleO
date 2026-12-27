import { say } from "virtual:words";
import { useId, useState } from "react";
import { useMessagePreferences, useSaveMessagePreferences, type MessagePreferences } from "@/api/messages";
import { SettingsSection } from "@/features/account/SettingsSection";
import { Banner } from "@/components/ui/Banner";
import { SWITCH_KNOB, SWITCH_TRACK } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState } from "@/components/ui/States";
import { problemMessage } from "@/lib/problems";
import { choose, useDeviceChoice } from "./device";

/**
 * The Messages choices on Account (ADR 0082): what the other side of a conversation can see, each mutual and on by
 * default, and what this browser does when a message arrives, both off until turned on.
 */
export default function MessageSettings() {
  const preferences = useMessagePreferences();
  const save = useSaveMessagePreferences();
  const notify = useDeviceChoice("notify");
  const sound = useDeviceChoice("sound");
  const [refused, setRefused] = useState<"blocked" | "unsupported" | null>(null);
  const shown = save.isPending ? save.variables : preferences.data;

  const set = (change: Partial<MessagePreferences>) => {
    if (preferences.data) {
      save.mutate({ ...preferences.data, ...change });
    }
  };

  // The browser's permission is asked for only here, as the person turns it on.
  const setNotify = async (on: boolean) => {
    setRefused(null);
    if (!on) {
      choose("notify", false);
      return;
    }
    if (typeof Notification === "undefined") {
      setRefused("unsupported");
      return;
    }
    if ((await Notification.requestPermission()) === "granted") {
      choose("notify", true);
    } else {
      setRefused("blocked");
    }
  };

  return (
    <SettingsSection id="messages-title" title="Messages">
      {preferences.isError && !preferences.data ? (
        <div className="py-4">
          <ErrorState
            error={preferences.error}
            what="your message choices"
            onRetry={() => void preferences.refetch()}
            retrying={preferences.isFetching}
          />
        </div>
      ) : shown ? (
        <>
          <SwitchRow
            label="Seen ticks"
            hint="They see when you've read their messages, and you see when they've read yours. Off: neither."
            testId="seen-ticks"
            checked={shown.seenTicks}
            disabled={save.isPending}
            onChange={(seenTicks) => set({ seenTicks })}
          />
          <SwitchRow
            label="Show when I'm online"
            hint="Someone you have a conversation with sees “Online” or “Active today”. Off: you don't see theirs."
            testId="show-online"
            checked={shown.showOnline}
            disabled={save.isPending}
            onChange={(showOnline) => set({ showOnline })}
          />
        </>
      ) : (
        [0, 1].map((row) => (
          <div key={row} className="flex h-18 flex-col justify-center gap-2">
            <SkeletonLine size="card" width="w-32" />
            <SkeletonLine size="caption" width="w-2/3" />
          </div>
        ))
      )}
      {save.isError && (
        <div className="py-2">
          <Banner tone="danger">{problemMessage(save.error)}</Banner>
        </div>
      )}
      <SwitchRow
        label="Browser notification"
        hint="While this tab is in the background: who wrote, never what they wrote. For this browser."
        testId="notify-browser"
        checked={notify}
        onChange={(on) => void setNotify(on)}
      />
      {refused && (
        <div className="py-2">
          <Banner tone="warning">
            {refused === "blocked"
              ? "Your browser is blocking notifications from IdleO. Allow them in its settings, then turn this on."
              : "This browser can't show notifications."}
          </Banner>
        </div>
      )}
      <SwitchRow
        label="Sound"
        hint="A short sound when a message arrives. For this browser."
        testId="notify-sound"
        checked={sound}
        onChange={(on) => choose("sound", on)}
      />
    </SettingsSection>
  );
}

/** A setting as a row of the card: what it is and what it does, with its switch at the end. */
function SwitchRow({
  label,
  hint,
  testId,
  checked,
  disabled = false,
  onChange,
}: {
  label: string;
  hint: string;
  testId: string;
  checked: boolean;
  disabled?: boolean;
  onChange: (on: boolean) => void;
}) {
  const id = useId();
  // The whole row is the label, so a thumb has all of it to hit; the switch is still named by the setting alone.
  return (
    <label className="flex min-h-14 cursor-pointer items-center gap-4 py-2">
      <span className="flex min-w-0 flex-1 flex-col gap-1">
        <span id={id} className="text-button text-ink">
          {say(label)}
        </span>
        <span id={`${id}-hint`} className="text-small text-ink-muted">
          {say(hint)}
        </span>
      </span>
      <span className="relative inline-flex shrink-0 items-center">
        <input
          type="checkbox"
          role="switch"
          aria-labelledby={id}
          aria-describedby={`${id}-hint`}
          data-testid={testId}
          checked={checked}
          disabled={disabled}
          onChange={(event) => onChange(event.target.checked)}
          className={SWITCH_TRACK}
        />
        <span aria-hidden="true" className={SWITCH_KNOB} />
      </span>
    </label>
  );
}
