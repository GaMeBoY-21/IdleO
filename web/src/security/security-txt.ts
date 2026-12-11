import { SECURITY } from "../site/paths.ts";

/**
 * `/.well-known/security.txt` (RFC 9116), written into every site at build time: where to report a security problem
 * (scripts/domain.ts) and the website's page that says how we handle it (/security/). It runs out 300 days after the
 * build, inside the RFC's year, so a site left unbuilt that long says plainly that it may be stale.
 */

/** The website's page that says how a report is handled (src/site/paths.ts); every site's security.txt points there. */
export const SECURITY_POLICY_PATH = SECURITY;
export const SECURITY_TXT_LIFE_DAYS = 300;

export function securityTxt({
  contact,
  policy,
  canonical,
  now,
}: {
  /** The address reports go to. */
  contact: string;
  /** The website's /security/ page, the same for every site. */
  policy: string;
  /** This file's own address on this site, when the build knows it. */
  canonical?: string;
  now: Date;
}): string {
  const expires = new Date(now.getTime() + SECURITY_TXT_LIFE_DAYS * 24 * 60 * 60 * 1000);
  return [
    `Contact: mailto:${contact}`,
    `Expires: ${expires.toISOString().replace(/\.\d{3}Z$/, "Z")}`,
    `Policy: ${policy}`,
    "Preferred-Languages: en",
    ...(canonical ? [`Canonical: ${canonical}`] : []),
    "",
  ].join("\n");
}
