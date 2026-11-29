import { brand } from "@/brand/brand";
import type { SiteContext } from "../context";
import { HOME_QUESTIONS, HOST_PATH, HOST_SHARE, renterPath } from "../marketing/content";
import {
  Actions,
  Developers,
  Estimate,
  Faq,
  FinalCall,
  Hero,
  LiveStrip,
  PriceCards,
  Sandbox,
  Story,
} from "../marketing/sections";
import { DOCS, EARN, RENT } from "../paths";

/**
 * The home page (ADR 0029, web/DESIGN.md "Marketing expression"): India's idle gaming laptops, woken up. The hero over
 * the light field; which GPU sizes are online now; the renter's and the host's paths told by scrolling; the sandbox as an
 * exploded view; the prices (live after the page has painted, "typical" until then); a host's estimate; the developers'
 * tools; the questions; and one last way in. Every figure is live, typical, an example or an estimate, and says which.
 */
export function Landing({ context }: { context: SiteContext }) {
  return (
    <div className="mk">
      <Hero
        id="what"
        kicker="India's peer-to-peer GPU cloud"
        lines={["Wake India's", "idle GPUs."]}
        lede={`Rent an RTX GPU by the minute from a gaming laptop nobody's using. Hosts keep ${HOST_SHARE}%, and every job runs sealed.`}
        actions={
          <Actions
            primary={{ href: RENT, label: "Rent a GPU" }}
            secondary={{ href: EARN, label: "Earn with your laptop" }}
          />
        }
        note={`${brand.name} is invite-only while it's in its pilot.`}
      />
      <LiveStrip apiUrl={context.apiUrl} />
      <Story
        id="paths"
        eyebrow="How it works"
        title="Two ways in. One sealed GPU."
        lede="Renters get an affordable GPU by the minute. Hosts earn from the hours their laptop would sit idle."
        paths={[renterPath(context.services), HOST_PATH]}
      />
      <Sandbox
        id="sandbox"
        eyebrow="The sandbox"
        title="Sealed, layer by layer."
        lede="Every job runs inside five layers, kept apart from the host's own files and home network."
        note="A host owns the laptop. Don't send truly secret data to community hosts."
      />
      <PriceCards id="pick" apiUrl={context.apiUrl} title="Pick a GPU" />
      <Estimate id="estimate" apiUrl={context.apiUrl} share={HOST_SHARE} calculator={`${EARN}#calculator`} />
      <Developers id="developers" docs={DOCS} />
      <Faq id="questions" questions={HOME_QUESTIONS} />
      <FinalCall
        id="final"
        title="Your first GPU is a minute away."
        actions={
          <Actions
            primary={{ href: context.links.getStarted, label: "Get started" }}
            secondary={{ href: EARN, label: "Earn with your laptop" }}
          />
        }
      />
    </div>
  );
}
