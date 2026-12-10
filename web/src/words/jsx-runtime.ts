import type { ElementType, Key, ReactNode } from "react";
import * as react from "react/jsx-runtime";
import { Link } from "wouter";
import { say, sayText } from "./say";

/**
 * React's JSX runtime, with every word an element shows in the reader's language (ADR 0066): used in place of React's own by a
 * build that has a language file (scripts/words-plugin.ts). Only real elements are translated, so a component is never handed
 * anything but what it was given, and a sentence with elements inside it, `<p>Adding <b>{amount}</b>…</p>`, is one sentence
 * whose `{0}` may move.
 */
const SAID = ["aria-label", "aria-description", "title", "placeholder", "alt"] as const;
/** Code, logs and what a person typed: never ours to translate. */
const UNSAID = new Set(["code", "pre", "kbd", "script", "style", "textarea"]);
/** Stands for an element inside a sentence: a private character and its place. */
const FIRST = 0xe100;

type Props = Record<string, unknown> & { children?: ReactNode };

function sentence(children: ReactNode[]): ReactNode[] {
  const parts: ReactNode[] = children.flat();
  if (!parts.some((part) => typeof part === "string" && part.trim() !== "")) {
    return children;
  }
  const kept: ReactNode[] = [];
  const english = parts
    .map((part) => {
      if (typeof part === "string" || typeof part === "number") {
        return String(part);
      }
      if (part === null || part === undefined || typeof part === "boolean") {
        return "";
      }
      kept.push(part);
      return String.fromCharCode(FIRST + kept.length - 1);
    })
    .join("");
  const said = sayText(english);
  if (said === english) {
    // No sentence of its own: each piece of text by itself, a component's children (a button's icon and words) included.
    return parts.map((part) => (typeof part === "string" ? sayText(part) : part));
  }
  return said
    .split(/([-])/)
    .filter((part) => part !== "")
    .map((part) => {
      const at = part.charCodeAt(0) - FIRST;
      return part.length === 1 && at >= 0 && at < kept.length ? kept[at] : part;
    });
}

export function translated(type: ElementType, props: Props): Props {
  // A fragment's text is shown as it stands, and the router's link makes its `a` without this runtime: both are said here too.
  const shown =
    typeof type === "string" || type === (react.Fragment as ElementType) || type === (Link as ElementType);
  if (!shown || UNSAID.has(type as string) || props.translate === "no") {
    return props;
  }
  const next: Props = { ...props };
  for (const name of SAID) {
    const value = next[name];
    if (typeof value === "string") {
      next[name] = say(value);
    }
  }
  if (typeof next.children === "string") {
    next.children = sayText(next.children);
  } else if (Array.isArray(next.children)) {
    next.children = sentence(next.children as ReactNode[]);
  }
  return next;
}

export const Fragment = react.Fragment;
export const jsx = (type: ElementType, props: Props, key?: Key) =>
  react.jsx(type, translated(type, props), key);
export const jsxs = (type: ElementType, props: Props, key?: Key) =>
  react.jsxs(type, translated(type, props), key);
