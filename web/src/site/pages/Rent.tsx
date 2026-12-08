import type { SiteContext } from "../context";
import { RENTER_QUESTIONS, renterPath } from "../marketing/content";
import { OpenCountries } from "../marketing/countries";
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
        kicker="For renters, by invite"
        lines={["Rent a GPU,", "by the minute."]}
        lede="Your model or your code, on an RTX GPU nobody's using."
        actions={
          <Actions
            primary={{ href: context.links.getStarted, label: "Rent a GPU" }}
            secondary={{ href: "#prices", label: "See the prices" }}
          />
        }
      />
      <Story id="steps" title="How it works" paths={[renterPath(context.services)]} />
      <PriceCards
        id="prices"
        apiUrl={context.apiUrl}
        typical={context.typical}
        title="What it costs right now"
      />
      <Sandbox
        id="sandbox"
        title="Sealed, layer by layer."
        note="A host owns the laptop: don't send truly secret data."
      />
      <OpenCountries side="renting" apiUrl={context.apiUrl} />
      <Faq id="questions" questions={RENTER_QUESTIONS} />
      <FinalCall
        id="final"
        title="Bring your model."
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
