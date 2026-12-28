/**
 * What a laptop needs to host, in words (ADR 0085): the website and the host site say it from here, and
 * scripts/site/hardware-words.test.ts holds the docs, the legal texts, the Windows app's setup and api/gpu-classes.json to
 * the same. The app's own check is the last word: it reads what the driver and Windows say.
 */
export const HOST_WINDOWS = "A Windows version that still gets security updates";
export const HOST_CARD = "An NVIDIA GTX 16 series or any RTX card, with 4 GB or more";
