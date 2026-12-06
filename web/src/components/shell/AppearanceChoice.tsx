import { Monitor, Moon, Sun } from "lucide-react";
import { useState } from "react";
import { config } from "@/config";
import { applyThemeChoice, readThemeChoice, type ThemeChoice } from "@/design/theme";
import { SectionHeader } from "@/components/ui/Headers";
import { cn } from "@/lib/cn";

const choices: { value: ThemeChoice; label: string; icon: typeof Sun }[] = [
  { value: "system", label: "Match my device", icon: Monitor },
  { value: "light", label: "Light", icon: Sun },
  { value: "dark", label: "Dark", icon: Moon },
];

/**
 * The theme, on Account (web/DESIGN.md "Colour"): a settings row, Match my device, Light or Dark as one segmented control,
 * remembered on this browser and shared with the website by a cookie on the parent domain. One group of radios.
 */
export function AppearanceChoice() {
  const [theme, setTheme] = useState<ThemeChoice>(readThemeChoice);
  return (
    <section aria-labelledby="appearance-title" className="flex flex-col">
      <SectionHeader id="appearance-title">Appearance</SectionHeader>
      <div className="flex flex-wrap items-center justify-between gap-4 border-t border-hairline py-4">
        <div className="flex min-w-0 flex-col gap-1">
          <p id="theme-label" className="text-button text-ink">
            Theme
          </p>
          <p className="text-small text-ink-muted">This browser only; the website follows it too.</p>
        </div>
        <div
          role="radiogroup"
          aria-labelledby="appearance-title"
          className="flex rounded-control border border-hairline bg-surface-1 p-1"
        >
          {choices.map(({ value, label, icon: Icon }) => (
            <button
              key={value}
              type="button"
              role="radio"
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
    </section>
  );
}
