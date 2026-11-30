import { themes } from "@/design/tokens";

/**
 * The brand mark's options (the website's lab, /lab/brand/): each drawn as SVG on a 24-unit grid, at the sizes it must
 * work at, on night and on white, beside the wordmark in the site's own type. For the product owner to choose from.
 */
const volt = themes.dark.volt;

function mark(kind: string, ink: string): string {
  switch (kind) {
    case "halo":
      return `<circle cx="12" cy="12" r="4.2" fill="${volt}"/>
        <path d="M 19.4 8.1 A 8.4 8.4 0 1 1 15.9 4.6" fill="none" stroke="${ink}" stroke-width="2.6" stroke-linecap="round"/>`;
    case "ripple":
      return `<circle cx="8" cy="16" r="4" fill="${volt}"/>
        <path d="M 13.2 10.8 A 7 7 0 0 1 14.8 17.8" fill="none" stroke="${ink}" stroke-width="2.4" stroke-linecap="round" transform="rotate(-45 8 16)"/>
        <path d="M 16.4 7.6 A 11.5 11.5 0 0 1 19.6 19.6" fill="none" stroke="${ink}" stroke-width="2.4" stroke-linecap="round" opacity="0.55" transform="rotate(-45 8 16)"/>`;
    default:
      return `<rect x="8.6" y="10.5" width="6.8" height="12" rx="1.6" fill="${ink}"/>
        <circle cx="12" cy="4.8" r="3.6" fill="${volt}"/>`;
  }
}

const svg = (kind: string, ink: string, size: number) =>
  `<svg viewBox="0 0 24 24" width="${size}" height="${size}" aria-hidden="true">${mark(kind, ink)}</svg>`;

for (const rows of document.querySelectorAll<HTMLElement>("[data-mark]")) {
  const kind = rows.dataset.mark!;
  rows.innerHTML = [
    ["night", themes.dark.ink],
    ["light", themes.light.ink],
  ]
    .map(
      ([tone, ink]) => `
      <div class="tile ${tone}">
        <div class="sizes">${[16, 24, 32, 64, 160].map((size) => svg(kind, ink!, size)).join("")}</div>
      </div>
      <div class="tile ${tone}">
        <span class="lockup">${svg(kind, ink!, 44)}idleo</span>
      </div>`,
    )
    .join("");
  rows.insertAdjacentHTML(
    "afterend",
    `<div class="giant">${svg(kind, themes.dark["hairline-strong"], 200)}idleo</div>`,
  );
}
