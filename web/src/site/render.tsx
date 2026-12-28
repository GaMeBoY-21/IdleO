import { renderToStaticMarkup } from "react-dom/server";
import { brand } from "@/brand/brand";
import type { PageDef, SiteContext } from "./context";
import type { EntryLinks } from "./paths";
import { Docs } from "./pages/Docs";
import { MAKERS } from "./help";
import { Earn } from "./pages/Earn";
import { Help, laptop } from "./pages/Help";
import { Gpus } from "./pages/Gpus";
import { Landing } from "./pages/Landing";
import { Legal, LEGAL_DESCRIPTIONS, LEGAL_TITLES } from "./pages/Legal";
import { Pricing } from "./pages/Pricing";
import { ReleasePage, Releases } from "./pages/Releases";
import { Rent } from "./pages/Rent";
import { Contact } from "./pages/Contact";
import { Security } from "./pages/Security";
import {
  API_OPERATIONS,
  CONTACT,
  EARN,
  GPUS,
  HELP_VIRTUALIZATION,
  LANDING,
  PRICING,
  releasePath,
  RELEASES,
  RENT,
  SECURITY,
} from "./paths";
import { Shell } from "./Shell";
import { heading, lede, largeButton, primaryButton, secondaryButton, pageHead } from "./ui";

/** For scripts/build-site.ts, which draws the pages in each language there is (ADR 0066). */
export { say, speak } from "virtual:words";

/**
 * Every public page (ADR 0029), by path: what its document says about it, and its body. scripts/build-site.ts writes
 * each into its folder, wraps it in the head (the style sheet, the CSP, the Open Graph tags) and gives it the one or
 * two small scripts it needs, if any. Nothing in here runs in the browser.
 */
export function pages(context: SiteContext): PageDef[] {
  const base = [
    {
      path: LANDING,
      title: `${brand.name}: rent a gaming GPU by the minute`,
      description:
        "Fine-tune a model or run your code on a gaming GPU nobody's using, by the minute. Open in India first. You bring your model, data and code; we provide the GPU.",
      body: <Landing context={context} />,
      islands: ["landing", "motion"],
      marketing: true,
    },
    {
      path: PRICING,
      title: `Pricing · ${brand.name}`,
      description:
        "What a GPU costs per hour by GPU memory, how billing works by the minute, and two typical examples.",
      body: <Pricing context={context} />,
      islands: ["pricing"],
    },
    {
      path: RENT,
      title: `Rent a GPU · ${brand.name}`,
      description:
        "How renting a GPU works, the GPUs online and what they cost right now, who could see your job, and the questions people ask first.",
      body: <Rent context={context} />,
      islands: ["pricing"],
      marketing: true,
    },
    {
      path: GPUS,
      title: `What each GPU can run · ${brand.name}`,
      description:
        "What consumer GPUs with 4 to 24 GB typically run: fine-tuning with QLoRA, batches and models.",
      body: <Gpus apiUrl={context.apiUrl} links={context.links} />,
      islands: ["gpus"],
    },
    {
      path: EARN,
      title: `Earn with your GPU · ${brand.name}`,
      description:
        "Rent out your gaming laptop or desktop while you aren't using it. How your laptop will be protected, what you need, and an honest earnings estimate.",
      body: <Earn apiUrl={context.apiUrl} links={context.links} typical={context.typical} />,
      islands: ["earn"],
      marketing: true,
    },
    {
      path: CONTACT,
      title: `Contact · ${brand.name}`,
      description: `Write to ${brand.name} about a session, money, hosting, your account or your data; and the grievance officer.`,
      body: <Contact apiUrl={context.apiUrl} />,
      islands: ["contact", "grievance"],
    },
    {
      path: SECURITY,
      title: `Security · ${brand.name}`,
      description: `How to report a security problem in ${brand.name}, and what we do with a report.`,
      body: <Security legal={context.legal} />,
      islands: ["reading"],
    },
  ] satisfies PageDef[];
  const docs = context.docs.map((page) => ({
    path: page.path,
    title: `${page.title} · Docs · ${brand.name}`,
    description: page.description,
    body: <Docs page={page} pages={context.docs} />,
    // The API reference used to hold the schemas too: an old link to one of them (#schema-…) is sent on to their page.
    islands: ["reading" as const, ...(page.path === API_OPERATIONS ? ["schemaLinks" as const] : [])],
  }));
  const help = MAKERS.map((maker) => ({
    path: `${HELP_VIRTUALIZATION}${maker.slug}/`,
    title: `Turn on virtualization · ${brand.name}`,
    description: `How to turn on virtualization in ${laptop(maker)}'s startup menu, which hosting needs.`,
    body: <Help maker={maker} />,
    islands: ["reading"] as PageDef["islands"],
  }));
  const legal = context.legal.map((page) => ({
    path: page.path,
    title: `${LEGAL_TITLES[page.page]} · ${brand.name}`,
    description:
      page.html === null
        ? `${LEGAL_TITLES[page.page]} of ${brand.name}, being drafted.`
        : LEGAL_DESCRIPTIONS[page.page](brand.name),
    body: <Legal page={page} pages={context.legal} apiUrl={context.apiUrl} />,
    islands: ["reading" as const, ...(page.page === "privacy" ? ["grievance" as const] : [])],
  }));
  const releases = [
    {
      path: RELEASES,
      title: `Releases · ${brand.name}`,
      description: `Every release of the ${brand.name} app for Windows, with the SHA-256 of each file.`,
      body: <Releases releases={context.releases} />,
      islands: ["reading" as const],
    },
    ...context.releases.map((release) => ({
      path: releasePath(release.version),
      title: `Version ${release.version} · ${brand.name}`,
      description: `What changed in version ${release.version}, its files' SHA-256 and how to check them.`,
      body: <ReleasePage release={release} releases={context.releases} />,
      islands: ["reading" as const],
    })),
  ];
  return [...base, ...releases, ...legal, ...docs, ...help];
}

/** One page's body as HTML inside the shared frame. */
export function renderPage(page: PageDef, links: EntryLinks, apiUrl: string | null = null): string {
  return renderToStaticMarkup(
    <Shell path={page.path} links={links} apiUrl={apiUrl}>
      {page.body}
    </Shell>,
  );
}

/** The page a path the website doesn't have answers with (404.html): not in the sitemap, and no part of the pages. */
export function notFoundPage(): PageDef {
  return {
    path: "/404/",
    title: `Page not found · ${brand.name}`,
    description: "This page isn't here.",
    body: (
      <section className={pageHead}>
        <h1 className={heading}>Page not found</h1>
        <p className={lede}>
          There is nothing at this address. It may have moved, or the link may be cut short.
        </p>
        <p className="mt-2 flex flex-wrap gap-2">
          <a href={LANDING} className={`${primaryButton} ${largeButton}`}>
            Go to the home page
          </a>
          <a href={CONTACT} className={`${secondaryButton} ${largeButton}`}>
            Contact us
          </a>
        </p>
      </section>
    ),
    islands: [],
  };
}
