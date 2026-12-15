import { cn } from "@/lib/cn";

/**
 * A placeholder with the shape of what's loading (web/DESIGN.md "States"). Hidden from screen readers; the region
 * around it announces itself.
 */
export function Skeleton({ className, tile = false }: { className?: string; tile?: boolean }) {
  return (
    <div aria-hidden="true" className={cn("skeleton", tile ? "rounded-card" : "rounded-tag", className)} />
  );
}

/**
 * Each text size's line height, and a bar a little shorter than it, so a line of skeleton is exactly as tall. The line
 * reads the size's own variable, so where a screen sets the scale a step down (`laptop-dense`, styles.css) it follows.
 */
const lines = {
  caption: ["h-(--text-caption--line-height)", "h-3"],
  small: ["h-(--text-small--line-height)", "h-3"],
  button: ["h-(--text-button--line-height)", "h-3"],
  body: ["h-(--text-body--line-height)", "h-4"],
  card: ["h-(--text-card--line-height)", "h-4"],
  section: ["h-(--text-section--line-height)", "h-5"],
  title: ["h-(--text-title--line-height)", "h-7"],
  hero: ["h-(--text-hero--line-height)", "h-9"],
  timer: ["h-14", "h-12"],
} as const;

/**
 * One line of text that hasn't arrived: the line's own height, so nothing moves when the text replaces it. Give
 * `md` when the text changes size at 768 px, as the hero figure does.
 */
export function SkeletonLine({
  size,
  md,
  width,
}: {
  size: keyof typeof lines;
  md?: keyof typeof lines;
  width: string;
}) {
  const [line, bar] = lines[size];
  return (
    <div aria-hidden="true" className={cn("flex items-center", line, md && mdLines[md][0])}>
      <div className={cn("skeleton", "rounded-control", bar, md && mdLines[md][1], width)} />
    </div>
  );
}

const mdLines = {
  caption: ["md:h-(--text-caption--line-height)", "md:h-3"],
  small: ["md:h-(--text-small--line-height)", "md:h-3"],
  button: ["md:h-(--text-button--line-height)", "md:h-3"],
  body: ["md:h-(--text-body--line-height)", "md:h-4"],
  card: ["md:h-(--text-card--line-height)", "md:h-4"],
  section: ["md:h-(--text-section--line-height)", "md:h-5"],
  title: ["md:h-(--text-title--line-height)", "md:h-7"],
  hero: ["md:h-(--text-hero--line-height)", "md:h-9"],
  timer: ["md:h-14", "md:h-12"],
} as const;
