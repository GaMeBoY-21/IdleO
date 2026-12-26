/** What an invite code opens (ADR 0058), as the console names it. */
export type Unlocks = "both" | "renting" | "hosting";

export const KINDS: [Unlocks, string][] = [
  ["both", "Renting and hosting"],
  ["renting", "Renting"],
  ["hosting", "Hosting"],
];

export const kindOf = (unlocks: string) => KINDS.find(([kind]) => kind === unlocks)?.[1] ?? unlocks;
