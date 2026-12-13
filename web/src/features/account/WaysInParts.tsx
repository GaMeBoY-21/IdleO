import { appLink } from "@/lib/site-links";

// The parts of Sign-in & security that need no data: WaysIn and the skeleton drawn while it loads both say them.

/** Ways in are added, changed and removed on the renter app only (ADR 0068); the other sites list them. */
export const EDITS = (import.meta.env.IDLEO_WEB_SITE ?? "app") === "app";

/** Where the sites that only list ways in send the person to change them. */
export function ChangeThemElsewhere() {
  return (
    <p className="text-small py-4 text-ink-muted">
      To add, change or remove a way to sign in, use{" "}
      <a className="underline" href={appLink("/account/security/")}>
        your account on the IdleO app
      </a>
      .
    </p>
  );
}
