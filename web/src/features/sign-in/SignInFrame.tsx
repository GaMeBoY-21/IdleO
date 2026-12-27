import type { ReactNode } from "react";
import { PageTitle } from "@/components/ui/Headers";
import { Wordmark } from "@/brand/Wordmark";
import { siteLink } from "@/lib/site-links";

/**
 * Every signed-out screen, the steps of joining, and the pages for a wrong link or a broken screen (web/DESIGN.md
 * "Sign-in"): one calm column, 400 px wide, with no card round it. The wordmark, the title and its line are centred and
 * stay where they are from step to step; what answers them is under them, each control the column's width.
 */
export function SignInFrame({
  title,
  lede,
  mark: done,
  children,
  back = false,
}: {
  title: string;
  /** What it came to, over the title: a tick. */
  mark?: ReactNode;
  /** What the screen asks, or says, in a sentence under the title. */
  lede?: ReactNode;
  children?: ReactNode;
  /** The wordmark leads back to the website's front door (the sign-in screen). */
  back?: boolean;
}) {
  const mark = <Wordmark className="text-title" />;
  return (
    <main className="signed-out">
      {back ? (
        <a href={siteLink("/")} aria-label="Back to the idleo website">
          {mark}
        </a>
      ) : (
        <div>{mark}</div>
      )}
      <header>
        {done}
        <PageTitle>{title}</PageTitle>
        {lede && <p>{lede}</p>}
      </header>
      {children}
    </main>
  );
}
