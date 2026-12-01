import { cn } from "@/lib/cn";
import { brand } from "./brand";
import {
  I_BOX,
  I_DOT,
  I_STEM,
  WORDMARK_DOT,
  WORDMARK_EM,
  WORDMARK_LETTERS,
  WORDMARK_VIEWBOX,
} from "./wordmark.gen";

/**
 * The wordmark (web/DESIGN.md "Brand"): the name in lowercase in the site's display type, its i's dot lit, the one mark
 * the brand has. Drawn as outlines (scripts/wordmark-path.py), so it is on every first screen with no font file to wait
 * for and never shows in another face. The letters take the text colour around it; the dot is `live`: volt on night,
 * the light theme's darker volt on white.
 */
export function Wordmark({ className }: { className?: string }) {
  return (
    <span className={cn("inline-block", className)}>
      <span className="sr-only">{brand.name.toLowerCase()}</span>
      <svg
        aria-hidden="true"
        viewBox={WORDMARK_VIEWBOX}
        width={`${WORDMARK_EM.width}em`}
        height={`${WORDMARK_EM.height}em`}
      >
        <path d={WORDMARK_LETTERS} fill="currentColor" />
        <path d={WORDMARK_DOT} className="fill-live" />
      </svg>
    </span>
  );
}

/** The lit i alone, for where the wordmark is too wide (a collapsed sidebar): the icon's mark, its stem in the text colour. */
export function BrandMark({ className }: { className?: string }) {
  return (
    <svg aria-hidden="true" viewBox={I_BOX} className={className}>
      <path d={I_STEM} fill="currentColor" />
      <path d={I_DOT} className="fill-live" />
    </svg>
  );
}
