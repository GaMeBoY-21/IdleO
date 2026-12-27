import type { SiteContext } from "../context";
import { HOME_QUESTIONS, HOSTING_TODAY, HOST_SHARE, RENTING_TODAY, renterSteps } from "../marketing/content";
import {
  Actions,
  Developers,
  Estimate,
  Faq,
  FinalCall,
  Kicker,
  Sandbox,
  section,
  SectionHead,
  Steps,
} from "../marketing/sections";
import { DOCS, EARN, RENT } from "../paths";
import { column } from "../ui";
import { PriceTable } from "./PriceTable";

/**
 * The home page (ADR 0029, ADR 0086, web/DESIGN.md "The website"), in seven sections: Earth at night; how it works, in
 * three steps with the product's own screens; the GPUs and their prices (the price table's typical ones as built, live
 * ones once they arrive); how a job is sealed in; what a laptop could earn; the developers' tools; and the questions with
 * one last way in. Every figure is live, typical, an example or an estimate, and says which.
 */
export function Landing({ context }: { context: SiteContext }) {
  return (
    <>
      <section className="night" data-scheme="night" aria-labelledby="what">
        <div className={`${column} night-frame`}>
          <div className="night-copy">
            <Kicker>Open in India first, by invite</Kicker>
            <h1 id="what" className="mk-h1">
              Wake the world&apos;s idle GPUs.
            </h1>
            <p className="max-w-lede text-lede text-ink-muted">
              Rent an RTX GPU by the minute, from a laptop nobody&apos;s using.
            </p>
            <Actions
              primary={{ href: RENT, label: "Rent a GPU" }}
              secondary={{ href: EARN, label: "Earn with your laptop" }}
            />
            <p className="text-small text-ink-subtle">{RENTING_TODAY}</p>
          </div>
          <div className="planet" data-planet="" aria-hidden="true" />
          <p className="night-note text-caption text-ink-subtle">
            The lights are an illustration, not live laptops. Places:{" "}
            <a className="underline underline-offset-4 hover:text-ink" href="https://www.geonames.org/">
              GeoNames
            </a>
            , CC BY 4.0.
          </p>
        </div>
      </section>
      <Steps id="how" title="How it works" steps={renterSteps(context.services)} />
      <section className={section} aria-labelledby="pick">
        <PriceTable
          apiUrl={context.apiUrl}
          typical={context.typical}
          head={<SectionHead id="pick" title="Pick a GPU" />}
        />
      </section>
      <Sandbox
        id="sealed"
        title="Sealed in, layer by layer"
        note="A host owns the laptop: don't send truly secret data."
      />
      <Estimate
        id="estimate"
        apiUrl={context.apiUrl}
        typical={context.typical}
        share={HOST_SHARE}
        calculator={`${EARN}#calculator`}
        note={`Hosts keep ${HOST_SHARE}%. ${HOSTING_TODAY}`}
      />
      <Developers id="developers" docs={DOCS} />
      <Faq id="questions" questions={HOME_QUESTIONS}>
        <FinalCall
          title="Wake one up."
          actions={
            <Actions
              primary={{ href: context.links.getStarted, label: "Get started" }}
              secondary={{ href: EARN, label: "Earn with your laptop" }}
            />
          }
        />
      </Faq>
    </>
  );
}
