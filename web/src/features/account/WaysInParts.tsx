import { appLink } from "@/lib/site-links";

// The parts of Signing in that need no data. WaysIn and the skeleton Account paints while it loads both say them,
// so their words wrap the same at every width and nothing below moves when WaysIn arrives.

/** Ways in are added, changed and removed on the renter app only (ADR 0068); the other sites list them. */
export const EDITS = (import.meta.env.IDLEO_WEB_SITE ?? "app") === "app";

/** Where the sites that only list ways in send the person to change them. */
export function ChangeThemElsewhere() {
  return (
    <p className="text-small py-4 text-ink-muted">
      To add, change or remove a way to sign in, use{" "}
      <a className="underline" href={appLink("/account/")}>
        your account on the IdleO app
      </a>
      .
    </p>
  );
}

export function PasskeysIntro() {
  return (
    <>
      <p className="text-button text-ink">Passkeys</p>
      <p className="max-w-prose text-small text-ink-muted">
        When something asks you to sign in again, a passkey on this device does instead. It doesn&apos;t sign
        you in.
      </p>
    </>
  );
}
