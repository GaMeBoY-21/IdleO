import { Monitor, Moon, Sun } from "lucide-react";
import { useState } from "react";
import { config } from "@/config";
import { applyThemeChoice, readThemeChoice, type ThemeChoice } from "@/design/theme";
import { cn } from "@/lib/cn";

const choices: { value: ThemeChoice; label: string; icon: typeof Sun }[] = [
  { value: "system", label: "Match my device", icon: Monitor },
  { value: "light", label: "Light", icon: Sun },
  { value: "dark", label: "Dark", icon: Moon },
];

/**
 * The theme, a row of Account's Profile (web/DESIGN.md "Colour"): Match my device, Light or Dark as one segmented control,
 * remembered on this browser and shared with the website by a cookie on the parent domain. One group of radios.
 */
export function AppearanceChoice() {
  const [theme, setTheme] = useState<ThemeChoice>(readThemeChoice);
  return (
    <div className="flex flex-wrap items-center justify-between gap-4 py-4">
      <div className="flex min-w-0 flex-col gap-1">
        <p id="theme-label" className="text-small font-medium text-ink-subtle">
          Appearance
        </p>
        <p className="text-body text-ink">This browser, and the website too</p>
      </div>
      <div
        role="radiogroup"
        aria-labelledby="theme-label"
        className="flex rounded-control border border-hairline bg-surface-1 p-1"
      >
        {choices.map(({ value, label, icon: Icon }) => (
          <button
            key={value}
            type="button"
            role="radio"
            value={value}
            aria-checked={theme === value}
            onClick={() => {
              setTheme(value);
              applyThemeChoice(value, config.siteUrl);
            }}
            className={cn(
              "flex min-h-control items-center gap-2 rounded-tag px-2 text-small transition-colors duration-press pointer-coarse:min-h-touch",
              theme === value ? "bg-surface-3 text-ink" : "text-ink-subtle hover:text-ink",
            )}
          >
            <Icon aria-hidden="true" className="size-4" strokeWidth={1.75} />
            {label}
          </button>
        ))}
      </div>
    </div>
  );
}
