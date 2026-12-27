import { useId, type CSSProperties, type ReactNode } from "react";

/**
 * Help that stays off the page (web/DESIGN.md "Typography"): a small "?" beside a label or a title, and what it would have said
 * in a popover under it. The browser's own popover does the work, so it costs no script: a press opens it, a press
 * anywhere else or Esc closes it, and the keyboard reaches it like any button. Where the browser can't anchor a popover,
 * it opens in the middle of the screen.
 */
export function Hint({ about, children }: { about: string; children: ReactNode }) {
  const id = `hint${useId().replace(/[^\w-]/g, "")}`;
  const anchor = { "--hint-anchor": `--${id}` } as CSSProperties;
  return (
    <>
      <button
        type="button"
        popoverTarget={id}
        aria-label={`About ${about}`}
        style={anchor}
        className="hint-anchor"
      >
        <span aria-hidden="true">?</span>
      </button>
      <div id={id} popover="auto" style={anchor} className="hint-popover">
        {children}
      </div>
    </>
  );
}
