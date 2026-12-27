import { cn } from "@/lib/cn";

/**
 * The public pages' few shared looks (web/DESIGN.md, ADR 0060): the same tokens and the same panels and buttons as the
 * app, written as class strings so the pages are plain HTML with no script. The app's components aren't imported:
 * nothing of the app reaches these pages (ADR 0029).
 */
const button =
  "inline-flex min-h-control items-center justify-center gap-2 rounded-control px-button text-button [transition-property:background-color] duration-press pointer-coarse:min-h-touch";

/** The one primary button of a screen: volt, with canvas text. */
export const primaryButton = cn(button, "bg-volt text-on-volt hover:bg-volt-hover active:bg-volt-pressed");
/** The frame's own "Get started", on every page: filled in the ink's colour, so volt is left for what the page itself asks. */
export const inkButton = cn(button, "bg-ink text-canvas hover:bg-ink-muted active:bg-ink-muted");
/** The secondary button beside it: surface-1 with a hairline border. */
export const secondaryButton = cn(
  button,
  "border border-hairline-strong bg-surface-1 text-ink hover:bg-surface-2",
);
export const largeButton = "min-h-10 rounded-control px-4";
export const link = "text-ink underline decoration-hairline-tertiary underline-offset-4 hover:decoration-ink";

/** A framed picture of the product, or a block of controls: a panel on the canvas, its figures labelled as examples. */
export const panel = "rounded-panel border border-hairline bg-surface-1 text-ink";
/** The "Example" label on a picture's figures: the rule against invented numbers still holds. */
export const exampleTag =
  "inline-flex items-center rounded-tag border border-hairline bg-surface-2 px-2 text-caption text-ink-subtle";
/** A field, at the height every control has; a select's arrow and a text box's growth are drawn in site.css. */
export const field =
  "min-h-control w-full rounded-control border border-control bg-surface-1 px-2 text-body text-ink pointer-coarse:min-h-touch";
/** A field's name over it, 8 px apart. */
export const fieldLabel = "flex flex-col gap-2 text-small font-medium text-ink";

/** The page's frame, as drawn: 1280 px with 32 px at the sides (16 on a phone). */
export const column = "mx-auto w-full max-w-site px-4 md:px-8";
/** A page's own head: its title, and one short paragraph beside or under it. */
export const pageHead = `${column} flex flex-col gap-4 pt-12 pb-10`;
/** A band of an inner page: 56 px between one and the next. */
export const band = `${column} pb-14`;
/** A band of the pricing page, further from the next: 80 px, under a title of its own. */
export const pricingBand = `${column} pb-20`;
export const bandTitle = "text-title text-ink";
/** A page's headline. */
export const heading = "text-title text-ink md:text-hero";
/** What a page says under its headline. */
export const lede = "max-w-prose text-card font-regular text-ink-subtle";
/** A sub-section's title on an inner page. */
export const sectionTitle = "text-section text-ink";
export const muted = "text-body text-ink-subtle";
