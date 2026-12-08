import { brand } from "@/brand/brand";
import type { SiteContext } from "../context";
import { RENTER_QUESTIONS, renterPath } from "../marketing/content";
import { OpenCountries } from "../marketing/countries";
import { SessionPanel } from "../marketing/panels";
import { Actions, Faq, FinalCall, Hero, PriceCards, Sandbox, Story } from "../marketing/sections";
import { DOCS, GPUS } from "../paths";
import { largeButton, secondaryButton } from "../ui";

/**
 * The renter's page (ADR 0058, web/DESIGN.md "Marketing expression"): what renting is, beside a session running; how it
 * works, told by scrolling; the GPUs and their prices right now (live after the page has painted, "typical" until then:
 * src/site/islands/pricing.ts); the sandbox as an exploded view; the questions; and where to read more. One button goes
 * into the renter app. No figure here is invented.
 */
export function Rent({ context }: { context: SiteContext }) {
  return (
    <div className="mk">
      <Hero
        id="rent-title"
        short
        kicker="For renters"
        lines={["Rent a GPU,", "by the minute."]}
        lede="Fine-tune a model, run your code or your own image on an RTX GPU someone isn't using. You pay for the minutes it ran, never more than the cap you set."
        actions={
          <Actions
            primary={{ href: context.links.getStarted, label: "Rent a GPU" }}
            secondary={{ href: "#prices", label: "See the prices" }}
          />
        }
        note={`${brand.name} is invite-only while it's in its pilot.`}
        aside={<SessionPanel />}
      />
      <Story
        id="steps"
        eyebrow="Renting"
        title="How it works"
        lede="Four steps from your laptop to someone's idle RTX and back."
        paths={[renterPath(context.services)]}
      />
      <PriceCards
        id="prices"
        apiUrl={context.apiUrl}
        typical={context.typical}
        title="The GPUs, and what they cost right now"
      />
      <Sandbox
        id="sandbox"
        eyebrow="The sandbox"
        title="Sealed, layer by layer."
        lede="Your job runs inside five layers, kept apart from the host's own files and home network."
        note="A host owns the laptop. Don't send truly secret data to community hosts."
      />
      <OpenCountries side="renting" apiUrl={context.apiUrl} />
      <Faq id="questions" questions={RENTER_QUESTIONS} />
      <FinalCall
        id="final"
        title="Bring your model. We'll find the GPU."
        actions={
          <div className="flex flex-wrap justify-center gap-2">
            <a href={DOCS} className={`${secondaryButton} ${largeButton}`}>
              Read the docs
            </a>
            <a href={GPUS} className={`${secondaryButton} ${largeButton}`}>
              What each GPU can run
            </a>
          </div>
        }
      />
    </div>
  );
}
