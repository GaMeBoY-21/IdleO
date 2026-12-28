import type { ReactNode } from "react";
import { brand } from "@/brand/brand";
import { Wordmark } from "@/brand/Wordmark";
import {
  API_OPERATIONS,
  CLI,
  CONTACT,
  DOCS,
  EARN,
  FAQ,
  GPUS,
  HOST_TERMS,
  LANDING,
  PRICING,
  PRIVACY,
  REFUNDS,
  RENT,
  SDK,
  RELEASES,
  SECURITY,
  TERMS,
  type EntryLinks,
} from "./paths";
import { column, inkButton, secondaryButton } from "./ui";

const NAV = [
  { href: RENT, label: "Rent" },
  { href: PRICING, label: "Pricing" },
  { href: GPUS, label: "GPUs" },
  { href: EARN, label: "Earn" },
  { href: DOCS, label: "Docs" },
] as const;

const FOOTER = [
  {
    title: "Product",
    links: [
      { href: RENT, label: "Rent" },
      { href: PRICING, label: "Pricing" },
      { href: GPUS, label: "GPUs" },
      { href: EARN, label: "Earn" },
    ],
  },
  {
    title: "Developers",
    links: [
      { href: DOCS, label: "Docs" },
      { href: CLI, label: "Command line" },
      { href: SDK, label: "Python SDK" },
      { href: API_OPERATIONS, label: "API" },
    ],
  },
  {
    title: "Help",
    links: [
      { href: FAQ, label: "FAQ" },
      { href: RELEASES, label: "Releases" },
      { href: CONTACT, label: "Contact" },
      { href: SECURITY, label: "Security" },
    ],
  },
] as const;

const LEGAL = [
  { href: TERMS, label: "Terms" },
  { href: HOST_TERMS, label: "Host terms" },
  { href: REFUNDS, label: "Refunds" },
  { href: PRIVACY, label: "Privacy" },
  { href: `${PRIVACY}#do-not-sell`, label: "Do not sell or share" },
] as const;

/** Appearance: the same three choices, in the same words, as the app's (src/components/shell/AppearanceChoice.tsx). */
const APPEARANCE = [
  { value: "system", label: "Match my device", icon: "M2 3h12v8H2zM6 14h4M8 11v3" },
  {
    value: "light",
    label: "Light",
    icon: "M8 5.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6M8 1.5v1.2M8 13.3v1.2M1.5 8h1.2M13.3 8h1.2M3.4 3.4l.9.9M11.7 11.7l.9.9M12.6 3.4l-.9.9M4.3 11.7l-.9.9",
  },
  { value: "dark", label: "Dark", icon: "M13.5 9.6A5.8 5.8 0 0 1 6.4 2.5a5.8 5.8 0 1 0 7.1 7.1z" },
] as const;

const quiet = "flex items-center text-ink-subtle hover:text-ink pointer-coarse:min-h-touch";

/**
 * The frame every public page shares (ADR 0029, web/DESIGN.md "The website"): one header, 60 px and at the top of the
 * window all along, with the wordmark, the pages, "Log in" and "Get started", both into the app at its own
 * address; and a short footer, the pages in three groups over one quiet line with the legal pages and the Appearance
 * switch. Plain markup; the switch is made to work by the one small script every page loads
 * (src/site/islands/theme.ts), and holds its place until then. On a phone the pages sit on a row of their own under
 * the wordmark and the two buttons, so nothing is hidden behind a menu that would need script.
 */
export function Shell({
  path,
  links,
  apiUrl = null,
  children,
}: {
  path: string;
  links: EntryLinks;
  /** The control plane's address, for the footer's status line (ADR 0056); none, and the line stays empty. */
  apiUrl?: string | null;
  children: ReactNode;
}) {
  const current = (href: string) => (path.startsWith(href) ? "page" : undefined);
  return (
    <>
      <a href="#content" className="skip sr-only">
        Skip to the content
      </a>
      <header className="site-header z-sticky border-b border-hairline bg-canvas">
        <div className={`${column} site-bar`}>
          <a href={LANDING} className="flex items-center text-ink" aria-label={`${brand.name} home`}>
            <Wordmark className="text-figure" />
          </a>
          <nav aria-label="Pages" className="flex items-center gap-1">
            {NAV.map((item) => (
              <a
                key={item.href}
                href={item.href}
                aria-current={current(item.href)}
                className="flex min-h-control items-center rounded-control px-2 text-button text-ink-subtle hover:text-ink aria-[current=page]:text-ink pointer-coarse:min-h-touch"
              >
                {item.label}
              </a>
            ))}
          </nav>
          <div className="flex items-center gap-2">
            <a href={links.logIn} className={secondaryButton}>
              Log in
            </a>
            <a href={links.getStarted} className={inkButton}>
              Get started
            </a>
          </div>
        </div>
      </header>
      <main id="content" tabIndex={-1}>
        {children}
      </main>
      <footer className="border-t border-hairline text-small">
        <div className={`${column} site-links pt-10 pb-8`}>
          <div className="flex flex-col gap-2">
            <Wordmark className="text-figure text-ink" />
            <p className="max-w-narrow text-balance text-ink-subtle">
              We provide the GPU; you bring your own model, data and code.
            </p>
            <p
              data-status=""
              data-api={apiUrl ?? ""}
              className="max-w-narrow text-ink-subtle"
              aria-live="polite"
            />
          </div>
          {FOOTER.map((group) => (
            <nav key={group.title} aria-label={group.title} className="flex flex-col">
              <p className="mb-1 text-small font-semibold text-ink">{group.title}</p>
              {group.links.map((item) => (
                <a key={item.href} href={item.href} className={`${quiet} min-h-control self-start`}>
                  {item.label}
                </a>
              ))}
            </nav>
          ))}
        </div>
        <div className="border-t border-hairline">
          <div className={`${column} flex flex-wrap items-center gap-x-6 gap-y-2 py-4`}>
            <span className="text-ink-subtle">© {brand.name}</span>
            <nav aria-label="Legal" className="flex flex-wrap gap-x-6 gap-y-2">
              {LEGAL.map((item) => (
                <a key={item.href} href={item.href} className={quiet}>
                  {item.label}
                </a>
              ))}
            </nav>
            <div
              role="group"
              aria-label="Appearance"
              data-appearance=""
              className="invisible ms-auto flex rounded-control border border-hairline"
            >
              {APPEARANCE.map((choice) => (
                <button
                  key={choice.value}
                  type="button"
                  aria-pressed="false"
                  aria-label={choice.label}
                  title={choice.label}
                  data-choice={choice.value}
                  className="flex size-8 items-center justify-center rounded-control text-ink-subtle hover:text-ink pointer-coarse:size-11"
                >
                  <svg
                    aria-hidden="true"
                    viewBox="0 0 16 16"
                    width="16"
                    height="16"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.4"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                  >
                    <path d={choice.icon} />
                  </svg>
                </button>
              ))}
            </div>
          </div>
        </div>
      </footer>
    </>
  );
}
