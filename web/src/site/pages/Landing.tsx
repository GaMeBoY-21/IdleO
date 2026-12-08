import type { SiteContext } from "../context";
import { HOME_QUESTIONS, HOST_SHARE } from "../marketing/content";
import { JourneyHero, LaptopFigure, Layers, Stage, Stop } from "../marketing/journey";
import { BookingPanel, EarningsPanel, PricePanel, SessionPanel } from "../marketing/panels";
import { Actions, Developers, Estimate, Faq, FinalCall, PriceCards } from "../marketing/sections";
import { DOCS, EARN, RENT } from "../paths";

/**
 * The home page (ADR 0029, ADR 0063, web/DESIGN.md "Marketing expression"): one journey, told by one camera. Earth at
 * night; down to India and into Bengaluru, where a renter's job finds a host's laptop; the lid opens and the GPU wakes; the
 * machine separates into the five sealed layers the job runs in; and back up to Earth, where hosts' laptops earn. Then
 * the prices (the price table's typical ones as built, live ones once they arrive), a host's estimate, the developers'
 * tools, the questions, and one last way in. The pictures tell it: a section is one headline of at most eight words and at
 * most one short line. Every figure is live, typical, an example or an estimate, and says which.
 */
export function Landing({ context }: { context: SiteContext }) {
  return (
    <div className="mk mk-home">
      <Stage />
      <JourneyHero
        id="what"
        kicker="Open in India first, by invite"
        lines={["Wake the", "world's", "idle GPUs."]}
        lede="Rent an RTX GPU by the minute, from a laptop nobody's using."
        actions={
          <Actions
            primary={{ href: RENT, label: "Rent a GPU" }}
            secondary={{ href: EARN, label: "Earn with your laptop" }}
          />
        }
      />
      <Stop
        id="across"
        stop="india"
        side="left"
        title="Gaming GPUs sleep while you do."
        figure={<div className="jr-glow" />}
      />
      <Stop
        id="book"
        stop="city"
        side="right"
        title="Book one. A laptop answers."
        text="You pay for the minutes it runs, up to your cap."
        panel={<BookingPanel />}
        figure={<div className="jr-glow" />}
      />
      <Stop
        id="host-laptop"
        stop="laptop"
        side="left"
        title="Plugged in, idle, priced by its owner."
        panel={<PricePanel />}
        figure={<LaptopFigure open={false} />}
      />
      <Stop
        id="runs"
        stop="open"
        side="right"
        title="The lid opens. Your job runs."
        panel={<SessionPanel />}
        figure={<LaptopFigure open />}
      />
      <Layers
        id="sealed"
        title="Sealed inside five layers."
        note="A host owns the laptop: don't send truly secret data."
      />
      <Stop
        id="hosts"
        stop="host"
        side="right"
        title="It's always night somewhere."
        text={`Hosts keep ${HOST_SHARE}%. Hosting opens after our safety tests.`}
        panel={<EarningsPanel />}
        figure={<div className="jr-glow" />}
      />
      <div className="jr-rest" data-stop="rest" data-steps={2}>
        <PriceCards id="pick" apiUrl={context.apiUrl} typical={context.typical} title="Pick a GPU." />
        <Estimate
          id="estimate"
          apiUrl={context.apiUrl}
          typical={context.typical}
          share={HOST_SHARE}
          calculator={`${EARN}#calculator`}
        />
        <Developers id="developers" docs={DOCS} />
        <Faq id="questions" questions={HOME_QUESTIONS} />
      </div>
      <FinalCall
        id="final"
        stop="calm"
        title="Wake one up."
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
