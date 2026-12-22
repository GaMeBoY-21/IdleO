import { say } from "virtual:words";
import { useState } from "react";
import { useMessagePreferences, useSaveMessagePreferences, type MessagePreferences } from "@/api/messages";
import { SettingsCard } from "@/features/account/SettingsCard";
import { Banner } from "@/components/ui/Banner";
import { Switch } from "@/components/ui/Inputs";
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
    <SettingsCard id="messages-title" title="Messages">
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
          <div className="py-2">
            <Switch
              label={say("Seen ticks")}
              hint="They see when you've read their messages, and you see when they've read yours. Off: neither."
              data-testid="seen-ticks"
              checked={shown.seenTicks}
              disabled={save.isPending}
              onChange={(event) => set({ seenTicks: event.target.checked })}
            />
          </div>
          <div className="py-2">
            <Switch
              label={say("Show when I'm online")}
              hint="Someone you have a conversation with sees “Online” or “Active today”. Off: you don't see theirs."
              data-testid="show-online"
              checked={shown.showOnline}
              disabled={save.isPending}
              onChange={(event) => set({ showOnline: event.target.checked })}
            />
          </div>
        </>
      ) : (
        [0, 1].map((row) => (
          <div key={row} className="flex h-20 flex-col justify-center gap-2">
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
      <div className="py-2">
        <Switch
          label={say("Browser notification")}
          hint="While this tab is in the background: who wrote, never what they wrote. For this browser."
          data-testid="notify-browser"
          checked={notify}
          onChange={(event) => void setNotify(event.target.checked)}
        />
        {refused && (
          <Banner tone="warning">
            {refused === "blocked"
              ? "Your browser is blocking notifications from IdleO. Allow them in its settings, then turn this on."
              : "This browser can't show notifications."}
          </Banner>
        )}
      </div>
      <div className="py-2">
        <Switch
          label={say("Sound")}
          hint="A short sound when a message arrives. For this browser."
          data-testid="notify-sound"
          checked={sound}
          onChange={(event) => choose("sound", event.target.checked)}
        />
      </div>
    </SettingsCard>
  );
}
