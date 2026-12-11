// The domain the sites are on: deploy/domain.env's, the one place it is written (ADR 0069), or IDLEO_DOMAIN's, to try
// another. A build's addresses are its own settings (IDLEO_SITE_URL and the rest); this is for what names the domain
// itself: where a security problem is reported, and the website's list of what that covers.
import { readFileSync } from "node:fs";

export function domain(): string {
  const file = readFileSync(new URL("../../deploy/domain.env", import.meta.url), "utf8");
  const found = process.env.IDLEO_DOMAIN || /^IDLEO_DOMAIN=(\S+)$/m.exec(file)?.[1];
  if (!found) {
    throw new Error("deploy/domain.env has no IDLEO_DOMAIN");
  }
  return found;
}

/** Where a security problem is reported: every site's security.txt, and the website's /security/ page (ADR 0062). */
export const securityContact = (): string => `security@${domain()}`;
