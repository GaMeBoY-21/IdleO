import { Star } from "lucide-react";
import { useRef, useState, type KeyboardEvent } from "react";
import { cn } from "@/lib/cn";

const STARS = [1, 2, 3, 4, 5] as const;

/**
 * Five stars of 24 px in buttons a finger can hit: one tap rates. Filled up to the rating; never colour alone, since
 * each says its number. One stop in the tab order; the arrow keys move between the stars, and Enter or Space rates.
 */
export function StarRow({
  value,
  disabled,
  onPick,
  label,
}: {
  value: number | null;
  disabled: boolean;
  onPick: (value: number) => void;
  label: string;
}) {
  const buttons = useRef<(HTMLButtonElement | null)[]>([]);
  const [focus, setFocus] = useState<number>(value ?? 1);
  const move = (event: KeyboardEvent<HTMLButtonElement>) => {
    const step =
      event.key === "ArrowRight" || event.key === "ArrowUp"
        ? 1
        : event.key === "ArrowLeft" || event.key === "ArrowDown"
          ? -1
          : 0;
    const to =
      event.key === "Home"
        ? 1
        : event.key === "End"
          ? 5
          : step === 0
            ? null
            : Math.min(5, Math.max(1, focus + step));
    if (to === null) {
      return;
    }
    event.preventDefault();
    setFocus(to);
    buttons.current[to - 1]?.focus();
  };
  const stop = value ?? focus;
  return (
    <div role="group" aria-label={label} className="-ms-2 flex">
      {STARS.map((star) => {
        const filled = value !== null && star <= value;
        return (
          <button
            key={star}
            ref={(element) => {
              buttons.current[star - 1] = element;
            }}
            type="button"
            disabled={disabled}
            tabIndex={star === stop ? 0 : -1}
            aria-label={`Rate ${star} of 5`}
            aria-pressed={value === star}
            value={star}
            onFocus={() => setFocus(star)}
            onKeyDown={move}
            onClick={() => onPick(star)}
            className="flex size-touch items-center justify-center rounded-control hover:bg-surface-2 disabled:cursor-default disabled:hover:bg-transparent"
          >
            <Star
              aria-hidden="true"
              className={cn("size-6", filled ? "text-ink" : "text-control")}
              fill={filled ? "currentColor" : "none"}
              strokeWidth={1.75}
            />
          </button>
        );
      })}
    </div>
  );
}
