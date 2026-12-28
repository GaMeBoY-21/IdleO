import { brand } from "@/brand/brand";
import type { Release } from "../context";
import { RELEASES, releasePath } from "../paths";
import { link, muted } from "../ui";
import { Reading, sectionsOf } from "./Reading";

const day = (date: string) =>
  new Date(`${date}T00:00:00Z`).toLocaleDateString("en-IN", {
    day: "numeric",
    month: "long",
    year: "numeric",
    timeZone: "UTC",
  });

const groups = (releases: Release[]) => [
  {
    title: "Releases",
    links: [
      { href: RELEASES, label: "All releases" },
      ...releases
        .slice(0, 8)
        .map((one) => ({ href: releasePath(one.version), label: one.version, name: true })),
    ],
  },
];

/** Every release of the Windows app (ADR 0094), newest first. */
export function Releases({ releases }: { releases: Release[] }) {
  return (
    <Reading label="Releases" groups={groups(releases)} path={RELEASES} title="Releases" sections={[]}>
      <div>
        <p>
          Every release of the {brand.name} app for Windows, with the SHA-256 of each file, so you can check
          that what you downloaded is what we published.
        </p>
        {releases.length === 0 ? (
          <p className={muted}>Nothing has been released yet. The first release will be listed here.</p>
        ) : (
          <ul>
            {releases.map((one) => (
              <li key={one.version}>
                <a className={link} href={releasePath(one.version)}>
                  Version {one.version}
                </a>
                , {day(one.released)}
              </li>
            ))}
          </ul>
        )}
      </div>
    </Reading>
  );
}

/** One release: what changed, its files and their hashes, and how to check them (scripts/site/releases.ts). */
export function ReleasePage({ release, releases }: { release: Release; releases: Release[] }) {
  return (
    <Reading
      label="Releases"
      groups={groups(releases)}
      path={releasePath(release.version)}
      title={`Version ${release.version}`}
      note={day(release.released)}
      sections={sectionsOf(release.html)}
    >
      <div className="docs" dangerouslySetInnerHTML={{ __html: release.html }} />
    </Reading>
  );
}
