// The domain the sites are on: deploy/domain.env's, the one place it is written (ADR 0069), or IDLEO_DOMAIN's, to try
// another. A build's addresses are its own settings (IDLEO_SITE_URL and the rest); this is for what names the domain
// itself: where a security problem is reported, and the website's list of what that covers.
import { readFileSync } from "node:fs";

const settings = (): string => readFileSync(new URL("../../deploy/domain.env", import.meta.url), "utf8");

export function domain(): string {
  const found = process.env.IDLEO_DOMAIN || /^IDLEO_DOMAIN=(\S+)$/m.exec(settings())?.[1];
  if (!found) {
    throw new Error("deploy/domain.env has no IDLEO_DOMAIN");
  }
  return found;
}

/** Whose server holds the database, and where (IDLEO_SERVER_PROVIDER, ADR 0080), as the privacy notice names them. */
const SERVERS: Record<string, { company: string; city: string }> = {
  aws: { company: "Amazon Web Services", city: "Mumbai" },
  digitalocean: { company: "DigitalOcean", city: "Bengaluru" },
};

export function server(): { company: string; city: string } {
  const provider = /^IDLEO_SERVER_PROVIDER=(\S+)$/m.exec(settings())?.[1] ?? "";
  const found = SERVERS[provider];
  if (!found) {
    throw new Error(`deploy/domain.env's IDLEO_SERVER_PROVIDER is "${provider}", which no server is at`);
  }
  return found;
}

/** Where a security problem is reported: every site's security.txt, and the website's /security/ page (ADR 0062). */
export const securityContact = (): string => `security@${domain()}`;
