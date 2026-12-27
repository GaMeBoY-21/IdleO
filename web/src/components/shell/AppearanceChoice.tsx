import { Monitor, Moon, Sun } from "lucide-react";
import { useState } from "react";
import { config } from "@/config";
import { applyThemeChoice, readThemeChoice, type ThemeChoice } from "@/design/theme";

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
    <div className="setting flex-wrap">
      <div className="setting-text">
        <p id="theme-label" className="setting-label">
          Appearance
        </p>
        <p className="text-body text-ink">This browser, and the website too</p>
      </div>
      <div role="radiogroup" aria-labelledby="theme-label" className="segments">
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
            className="segment"
          >
            <Icon aria-hidden="true" className="size-4" strokeWidth={1.75} />
            {label}
          </button>
        ))}
      </div>
    </div>
  );
}
