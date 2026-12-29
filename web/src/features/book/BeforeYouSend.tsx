import { BEFORE_YOU_SEND } from "@/lib/who-can-see";

/** Before anything is sent, always in view (ADR 0038): the laptop is its host's own. */
export function BeforeYouSend() {
  return (
    <p className="p-4 text-small text-ink-subtle" data-testid="before-you-send">
      {BEFORE_YOU_SEND}
    </p>
  );
}
