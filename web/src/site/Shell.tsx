import type { ReactNode } from "react";
import { brand } from "@/brand/brand";
import { Wordmark } from "@/brand/Wordmark";
import {
  CONTACT,
  DOCS,
  EARN,
  GPUS,
  LANDING,
  PRICING,
  HOST_TERMS,
  PRIVACY,
  REFUNDS,
  SECURITY,
  TERMS,
  type EntryLinks,
} from "./paths";
import { column, secondaryButton, primaryButton } from "./ui";

/** The machine-readable security contact (RFC 9116), which scripts/build-site.ts writes. */
const SECURITY_TXT = "/.well-known/security.txt";

const NAV = [
  { href: PRICING, label: "Pricing" },
  { href: GPUS, label: "GPUs" },
  { href: EARN, label: "Earn" },
  { href: DOCS, label: "Docs" },
] as const;

const FOOTER = [
  {
    title: "Product",
    links: [
      { href: PRICING, label: "Pricing" },
      { href: GPUS, label: "GPUs" },
      { href: EARN, label: "Earn" },
    ],
  },
  { title: "Developers", links: [{ href: DOCS, label: "Docs" }] },
  {
    title: "Company",
    links: [
      { href: CONTACT, label: "Contact" },
      { href: TERMS, label: "Terms" },
      { href: HOST_TERMS, label: "Host terms" },
      { href: REFUNDS, label: "Refunds" },
      { href: PRIVACY, label: "Privacy" },
      { href: `${PRIVACY}#do-not-sell`, label: "Do not sell or share" },
      { href: SECURITY, label: "Security" },
      { href: SECURITY_TXT, label: "security.txt", code: true },
    ],
  },
] as const;

/** Appearance: the same three choices, in the same words, as the app's (src/components/shell/AppearanceChoice.tsx). */
const APPEARANCE = [
  { value: "system", label: "Match my device" },
  { value: "light", label: "Light" },
  { value: "dark", label: "Dark" },
] as const;

/**
 * The frame every public page shares (ADR 0029): the header with the wordmark, the pages, "Log in" and the volt "Get
 * started" button, both into the app at its own address, and the footer with its Appearance switch. Plain markup; the
 * switch is made to work by the one small script every page loads (src/site/islands/theme.ts), and holds its place until
 * then. On a phone the pages sit on a row of their own under the wordmark and the two buttons, so nothing is hidden
 * behind a menu that would need script. On the marketing pages (`marketing`: home, Rent and Earn, web/DESIGN.md "Marketing
 * expression") the header lies over the night hero, its links draw their underline in, and the footer ends on the large
 * wordmark.
 */
export function Shell({
  path,
  links,
  apiUrl = null,
  marketing = false,
  children,
}: {
  path: string;
  links: EntryLinks;
  /** The control plane's address, for the footer's status line (ADR 0056); none, and the line stays empty. */
  apiUrl?: string | null;
  marketing?: boolean;
  children: ReactNode;
}) {
  const current = (href: string) =>
    path === href || (href !== LANDING && path.startsWith(href)) ? "page" : undefined;
  return (
    <>
      <a href="#content" className="skip sr-only">
        Skip to the content
      </a>
      <header
        className={marketing ? "mk-header" : "border-b border-hairline"}
        data-scheme={marketing ? "night" : undefined}
      >
        <div className={`${column} flex flex-wrap items-center justify-between gap-x-6 gap-y-2 py-4`}>
          <a
            href={LANDING}
            className="flex min-h-touch items-center text-ink"
            aria-label={`${brand.name} home`}
          >
            <Wordmark className="text-title" />
          </a>
          <nav aria-label="Pages" className="order-last flex w-full gap-1 md:order-none md:w-auto">
            {NAV.map((item) => (
              <a
                key={item.href}
                href={item.href}
                aria-current={current(item.href)}
                className={`flex min-h-control items-center rounded-control px-2 text-button text-ink-subtle hover:text-ink aria-[current=page]:text-ink pointer-coarse:min-h-touch ${marketing ? "mk-u" : "hover:bg-surface-2"}`}
              >
                {item.label}
              </a>
            ))}
          </nav>
          <div className="flex items-center gap-2">
            <a href={links.logIn} className={secondaryButton}>
              Log in
            </a>
            <a href={links.getStarted} className={primaryButton}>
              Get started
            </a>
          </div>
        </div>
      </header>
      <main id="content" tabIndex={-1}>
        {children}
      </main>
      <footer
        className={`${column} ${marketing ? "mk-footer" : ""} flex flex-col gap-12 pt-12 pb-10 md:pt-16`}
      >
        <div className="grid grid-cols-1 gap-8 text-small sm:grid-cols-2 md:grid-cols-4">
          {FOOTER.map((group) => (
            <nav key={group.title} aria-label={group.title} className="flex flex-col gap-1">
              <p className="mb-1 text-eyebrow text-ink-tertiary">{group.title}</p>
              {group.links.map((item) => (
                <a
                  key={item.href}
                  href={item.href}
                  translate={"code" in item ? "no" : undefined}
                  className="mk-u flex min-h-control items-center self-start text-ink-subtle hover:text-ink pointer-coarse:min-h-touch"
                >
                  {item.label}
                </a>
              ))}
            </nav>
          ))}
          <div className="flex flex-col gap-1">
            <p id="appearance" className="mb-1 text-eyebrow text-ink-tertiary">
              Appearance
            </p>
            <div
              role="group"
              aria-labelledby="appearance"
              data-appearance=""
              className="invisible flex flex-wrap gap-1"
            >
              {APPEARANCE.map((choice) => (
                <button
                  key={choice.value}
                  type="button"
                  aria-pressed="false"
                  data-choice={choice.value}
                  className="min-h-control rounded-control border border-hairline bg-surface-1 px-button text-button text-ink-subtle hover:bg-surface-2 pointer-coarse:min-h-touch"
                >
                  {choice.label}
                </button>
              ))}
            </div>
          </div>
        </div>
        <p
          data-status=""
          data-api={apiUrl ?? ""}
          className="min-h-6 text-small text-ink-subtle"
          aria-live="polite"
        />
        <p className="text-small text-ink-tertiary">
          © {brand.name}. We provide the GPU; you bring your own model, data and code.
        </p>
        {marketing && (
          <div
            className="mk-wordmark overflow-hidden"
            aria-hidden="true"
            data-name={brand.name.toLowerCase()}
          />
        )}
      </footer>
    </>
  );
}
