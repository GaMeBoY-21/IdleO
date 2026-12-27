import type { SiteContext } from "../context";
import { RENTER_QUESTIONS, RENTING_TODAY, renterSteps } from "../marketing/content";
import { OpenCountries } from "../marketing/countries";
import { Actions, Faq, FinalCall, Hero, Sandbox, Steps } from "../marketing/sections";
import { DOCS, GPUS, PRICING } from "../paths";
import { panel, sectionTitle } from "../ui";
import { PriceTable } from "./PriceTable";

/**
 * The renter's page (ADR 0058, web/DESIGN.md "The website"): what renting is, beside the
 * prices right now (live after the page has painted, "typical" until then: src/site/islands/pricing.ts); how it works, in
 * three steps; how a job
 * is sealed in; the questions; and where to read more. One button goes into the renter app. No figure here is invented.
 */
export function Rent({ context }: { context: SiteContext }) {
  return (
    <>
      <Hero
        id="rent-title"
        kicker="For renters, by invite"
        title="Rent a GPU, by the minute."
        lede="Your model or your code, on an RTX GPU nobody's using."
        actions={
          <Actions
            primary={{ href: context.links.getStarted, label: "Rent a GPU" }}
            secondary={{ href: PRICING, label: "How pricing works" }}
          />
        }
        note={RENTING_TODAY}
      >
        <section className={`${panel} p-6`} aria-labelledby="prices">
          <PriceTable
            compact
            apiUrl={context.apiUrl}
            typical={context.typical}
            head={
              <h2 id="prices" className={sectionTitle}>
                What it costs
              </h2>
            }
          />
        </section>
      </Hero>
      <Steps id="steps" title="How it works" steps={renterSteps(context.services)} />
      <Sandbox
        id="sandbox"
        title="Sealed, layer by layer"
        note="A host owns the laptop: don't send truly secret data."
      />
      <OpenCountries side="renting" apiUrl={context.apiUrl} />
      <Faq id="questions" questions={RENTER_QUESTIONS}>
        <FinalCall
          title="Bring your model."
          actions={
            <Actions
              primary={{ href: DOCS, label: "Read the docs" }}
              secondary={{ href: GPUS, label: "What each GPU can run" }}
            />
          }
        />
      </Faq>
    </>
  );
}
