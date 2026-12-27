/**
 * The renter app's own addresses that moved, permanently, query and all (scripts/postbuild.ts): booking a GPU became picking
 * one (ADR 0087), and old emails, bookmarks and the docs still say /book/.
 *
 * Picking is at /browse/ and renting at /start/: /gpus/ and /rent/ are the website's own pages, and no two sites share one
 * (scripts/site/split.test.ts).
 *
 * Read by the build too, so it imports nothing.
 */
export const MOVED_IN_APP: Readonly<Record<string, string>> = { "/book/": "/browse/" };
