import { say } from "virtual:words";
import { Check, CheckCheck, Clock3 } from "lucide-react";
import { cn } from "@/lib/cn";
import { exactly, formatTime } from "@/lib/time";
import { tickWords, type Tick } from "./rules";

/**
 * How far a message of the person's own has got (ADR 0082): a clock while it's sending, one tick once the server has it,
 * two once an app of theirs received it, two in the accent colour once it was seen. The state is in words too, on hover
 * and for a screen reader, so it never depends on colour alone.
 */
export function Ticks({
  state,
  seenAt,
  className,
}: {
  state: Tick;
  seenAt?: string | null | undefined;
  className?: string;
}) {
  const word = say(tickWords[state]);
  const words = state === "seen" && seenAt ? `${word} ${formatTime(seenAt)}` : word;
  const Icon = state === "sending" ? Clock3 : state === "sent" ? Check : CheckCheck;
  return (
    <span
      role="img"
      aria-label={words}
      title={state === "seen" && seenAt ? `${word} ${exactly(seenAt)}` : word}
      data-testid="tick"
      data-state={state}
      className={cn("inline-flex shrink-0", state === "seen" && "text-live", className)}
    >
      <Icon aria-hidden="true" className="size-4" strokeWidth={2} />
    </span>
  );
}
