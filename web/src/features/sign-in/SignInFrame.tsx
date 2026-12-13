import type { ReactNode } from "react";
import { PageTitle } from "@/components/ui/Headers";
import { Wordmark } from "@/brand/Wordmark";
import { Tile } from "@/components/ui/Tile";
import { cn } from "@/lib/cn";
import { siteLink } from "@/lib/site-links";

/**
 * The signed-out screens, and the pages for a wrong link or a broken screen (web/DESIGN.md "Sign-in"): one calm column,
 * centred in the window both ways, the wordmark over it. Sign-in itself (`plain`) is 400 px of page with no card around
 * it: its title and line centred, then what answers them. The other screens hold their question in one card, at most
 * 600 px wide.
 */
export function SignInFrame({
  title,
  lede,
  children,
  plain = false,
  back = false,
}: {
  title: string;
  /** One muted line under the title. */
  lede?: ReactNode;
  children: ReactNode;
  /** The sign-in screen: the column itself, no card. */
  plain?: boolean;
  /** The wordmark leads back to the website's front door (the sign-in screen). */
  back?: boolean;
}) {
  const heading = (
    <div className={cn("flex flex-col gap-2", plain && "items-center text-center")}>
      <PageTitle>{title}</PageTitle>
      {lede && <p className="text-body text-ink-subtle">{lede}</p>}
    </div>
  );
  return (
    <main className="flex min-h-dvh flex-col items-center px-4 pt-8 pb-12 md:justify-center md:py-12">
      <div
        className={cn("flex w-full flex-col gap-8", plain ? "max-w-signin" : "max-w-narrow md:max-w-card")}
      >
        {back ? (
          <a
            href={siteLink("/")}
            aria-label="Back to the idleo website"
            className={cn("flex min-h-touch items-center text-ink", plain ? "self-center" : "self-start")}
          >
            <Wordmark className="text-title" />
          </a>
        ) : (
          <Wordmark className={cn("text-title text-ink", plain ? "self-center" : "self-start")} />
        )}
        {plain ? (
          <div className="flex flex-col gap-8">
            {heading}
            {children}
          </div>
        ) : (
          <Tile as="div" size="lg" className="flex flex-col gap-4">
            {heading}
            {children}
          </Tile>
        )}
      </div>
    </main>
  );
}
