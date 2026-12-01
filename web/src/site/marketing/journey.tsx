import type { ReactNode } from "react";
import { GPU_CLASSES } from "../gpus";
import { column, exampleTag } from "../ui";
import { order } from "./sections";

/**
 * The home page's journey (web/DESIGN.md "Marketing expression", ADR 0063): the sections the motion build's camera
 * stops at (src/motion/journey.ts), each named by `data-stop`. Every stop is whole as HTML: its words, its product panel,
 * and its own figure, which steps aside only while the live scene runs (html[data-journey="on"]) and shows the same
 * thing in 3D. Stops alternate sides, so the subject and the words never share a place.
 */

/** The fixed stage the journey draws on, behind every section. */
export function Stage() {
  return <div className="jr-stage" data-field="journey" data-scheme="night" aria-hidden="true" />;
}

/** The opening: India at night, the words on the left, never under the map. */
export function JourneyHero({
  id,
  kicker,
  lines,
  lede,
  actions,
  note,
}: {
  id: string;
  kicker: string;
  lines: string[];
  lede: ReactNode;
  actions: ReactNode;
  note: ReactNode;
}) {
  return (
    <section className="jr-hero" data-stop="orbit" data-scheme="night" data-hero="" aria-labelledby={id}>
      <div className="jr-hero-art" aria-hidden="true">
        <div className="jr-still" data-still="" />
      </div>
      <div className={`${column} jr-hero-grid`}>
        <div className="jr-hero-copy">
          <span
            className="mk-mono mk-enter inline-flex items-center gap-2 self-start rounded-full border border-hairline-strong bg-surface-1 px-4 py-1 text-caption text-ink-muted"
            style={order(0)}
          >
            <span className="mk-dot" />
            {kicker}
          </span>
          <h1 id={id} className="jr-h1">
            {lines.map((line, index) => (
              <span key={line} className="mk-rise">
                <span style={order(index)}>{line}</span>
              </span>
            ))}
          </h1>
          <p className="mk-enter max-w-lede text-lede text-ink-muted" style={order(1)}>
            {lede}
          </p>
          <div className="mk-enter" style={order(2)}>
            {actions}
          </div>
          <div className="mk-enter text-small text-ink-subtle" style={order(3)}>
            {note}
          </div>
        </div>
        <div className="jr-hero-foot">
          <p className="mk-mono text-caption text-ink-subtle">
            {GPU_CLASSES.map((gpu) => `${gpu.gb} GB`).join(" · ")} · billed by the minute
          </p>
          <p className="text-caption text-ink-tertiary">
            The points of light are an illustration, not live laptops.
          </p>
        </div>
      </div>
    </section>
  );
}

/**
 * One stop: its words and panel on one side, its subject on the other (the scene, or the figure when the scene isn't
 * running). The frame stays while the camera moves to the next stop.
 */
export function Stop({
  id,
  stop,
  side,
  eyebrow,
  title,
  text,
  panel,
  figure,
  tall = false,
}: {
  id: string;
  stop: string;
  side: "left" | "right";
  eyebrow: string;
  title: string;
  text: ReactNode;
  panel?: ReactNode;
  /** What the scene shows here, drawn in the page for when it isn't running. */
  figure: ReactNode;
  tall?: boolean;
}) {
  return (
    <section
      className={`jr-stop ${tall ? "jr-tall" : ""}`}
      data-stop={stop}
      data-side={side}
      data-scheme="night"
      aria-labelledby={id}
    >
      <div className={`${column} jr-frame`}>
        <div className="jr-copy">
          <p className="mk-mono text-caption text-ink-subtle" data-reveal="">
            {eyebrow}
          </p>
          <h2 id={id} className="jr-h2" data-lines="">
            {title}
          </h2>
          <div className="text-lede text-ink-muted" data-reveal="">
            {text}
          </div>
          {panel && (
            <div className="jr-panel" data-reveal="">
              {panel}
            </div>
          )}
        </div>
        <div className="jr-art" aria-hidden="true">
          <div className="jr-figure">{figure}</div>
        </div>
      </div>
    </section>
  );
}

const LAYERS = [
  {
    name: "The GPU",
    text: "The host's RTX GPU, given to your job alone for the minutes it runs.",
  },
  {
    name: "Sealed Linux space",
    text: "A separate Linux system just for jobs, kept apart from the host's Windows.",
  },
  {
    name: "Container",
    text: "Your job runs as a plain user, with every extra power dropped and its system read-only.",
  },
  {
    name: "Firewall",
    text: "The internet, yes. The host's router, printer and other devices, never.",
  },
  {
    name: "Encrypted scratch disk",
    text: "A fresh disk for every job, with a key that exists only while it runs.",
  },
] as const;

/**
 * The sandbox, given room: five steps of the scroll, one layer each. The scene separates the host's laptop into its
 * layers and lights the one being read; as HTML, the layers stand as an exploded stack beside the list.
 */
export function Layers({
  id,
  eyebrow,
  title,
  note,
}: {
  id: string;
  eyebrow: string;
  title: string;
  note: ReactNode;
}) {
  return (
    <section
      className="jr-stop jr-layers"
      data-stop="layers"
      data-steps={LAYERS.length}
      data-side="left"
      data-scheme="night"
      aria-labelledby={id}
    >
      <div className={`${column} jr-frame`}>
        <div className="jr-copy">
          <p className="mk-mono text-caption text-ink-subtle" data-reveal="">
            {eyebrow}
          </p>
          <h2 id={id} className="jr-h2" data-lines="">
            {title}
          </h2>
          <ol className="jr-layer-list">
            {LAYERS.map((layer, index) => (
              <li key={layer.name} data-layer-step={index}>
                <span className="mk-step-n">{String(index + 1).padStart(2, "0")}</span>
                <span className="flex flex-col gap-1">
                  <span className="text-card">{layer.name}</span>
                  <span className="text-small text-ink-subtle">{layer.text}</span>
                </span>
              </li>
            ))}
          </ol>
          <p className="text-small text-ink-subtle">{note}</p>
        </div>
        <div className="jr-art" aria-hidden="true">
          <div className="jr-figure mk-stack-view">
            <div className="mk-stack">
              {LAYERS.map((layer, index) => (
                <div
                  key={layer.name}
                  className="mk-layer absolute inset-0 flex items-end rounded-panel border border-hairline-strong bg-surface-2 p-4 text-caption text-ink-muted"
                  style={order(index)}
                >
                  {layer.name}
                </div>
              ))}
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}

/** A laptop drawn in the page, for the stops whose subject is the host's machine when the scene isn't running. */
export function LaptopFigure({ open }: { open: boolean }) {
  return (
    <div className={`jr-laptop ${open ? "is-open" : ""}`}>
      <div className="jr-laptop-lid">
        {open && (
          <div className="jr-laptop-screen mk-mono">
            <span>idleo-agent · lease renewed</span>
            <span>sandbox · sealed linux space up</span>
            <span>epoch 2/3 step 480 loss 0.488</span>
            <span className="text-live">epoch 3/3 step 600 loss 0.431</span>
          </div>
        )}
      </div>
      <div className="jr-laptop-base" />
      <span className={`${exampleTag} jr-laptop-tag`}>Example</span>
    </div>
  );
}
