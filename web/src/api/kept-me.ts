import type { components } from "./schema.gen";

/**
 * All of the account that's kept in this browser (persisted-cache.ts; docs/reference/personal-data-map.md): what the frame
 * draws before anything is fetched, and what decides whether to draw it. Never the whole email address, how they sign in,
 * or anything else a first paint doesn't use: a screen that shows those fetches them once it has painted.
 */
export type KeptMe = {
  displayName: string | null;
  /** The part of the email before the @: the name in the frame, for someone who hasn't given one. */
  emailName: string | null;
  status: string;
  accepted: boolean;
  /** Whether the account has its username (ADR 0077); missing from what an older visit kept. */
  named?: boolean;
  unreadNotifications: number;
  /** The sides the account has unlocked (ADR 0058); missing from what an older visit kept. */
  unlocked?: string[];
  /** Where the account is and how it reads (ADR 0066), so a first paint is in its currency. */
  region?: components["schemas"]["AccountRegion"];
};

export const KEPT_ME_KEY = ["kept-me"] as const;

export const keptMe = (me: components["schemas"]["MeResponse"]): KeptMe => ({
  displayName: me.displayName ?? null,
  emailName: me.email?.split("@")[0] ?? null,
  status: me.status,
  accepted: me.notices.accepted,
  named: me.username != null,
  unreadNotifications: me.unreadNotifications,
  unlocked: me.unlocked,
  region: me.region,
});
