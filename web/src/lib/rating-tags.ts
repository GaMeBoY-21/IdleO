/**
 * The quick tags a renter taps after the stars (ADR 0028's addendum), as the control plane names them: good ones go
 * with 4 or 5 stars, problems with 1 to 3. The words are the one place they're written.
 */
export const GOOD_TAGS = ["fast", "stable", "started-quickly", "as-described"] as const;
export const PROBLEM_TAGS = ["slow", "disconnected", "slow-to-start", "not-as-described"] as const;

export type RatingTag = (typeof GOOD_TAGS)[number] | (typeof PROBLEM_TAGS)[number];

export const TAG_WORDS: Record<RatingTag, string> = {
  fast: "Fast",
  stable: "Stable",
  "started-quickly": "Started quickly",
  "as-described": "As described",
  slow: "Slow",
  disconnected: "Disconnected",
  "slow-to-start": "Slow to start",
  "not-as-described": "Not as described",
};

/** 4 stars and up is a good session. */
export const GOOD_FROM = 4;

/** The tags that go with these stars. */
export const tagsFor = (stars: number): readonly RatingTag[] =>
  stars >= GOOD_FROM ? GOOD_TAGS : PROBLEM_TAGS;

/** Whether the server's tag is one this build knows. */
export const isRatingTag = (tag: string): tag is RatingTag => Object.hasOwn(TAG_WORDS, tag);

/** A tag's words, or the tag itself for one this build doesn't know yet. */
export const tagWords = (tag: string): string => (isRatingTag(tag) ? TAG_WORDS[tag] : tag);
