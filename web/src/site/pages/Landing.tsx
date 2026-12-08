import { brand } from "@/brand/brand";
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
 * tools, the questions, and one last way in. Every figure is live, typical, an example or an estimate, and says which.
 */
export function Landing({ context }: { context: SiteContext }) {
  return (
    <div className="mk mk-home">
      <Stage />
      <JourneyHero
        id="what"
        kicker="The world's peer-to-peer GPU cloud"
        lines={["Wake the", "world's", "idle GPUs."]}
        lede={`Rent an RTX GPU by the minute from a gaming laptop nobody's using. Hosts keep ${HOST_SHARE}%, and every job runs sealed.`}
        actions={
          <Actions
            primary={{ href: RENT, label: "Rent a GPU" }}
            secondary={{ href: EARN, label: "Earn with your laptop" }}
          />
        }
        note={`${brand.name} is open in India first, and invite-only while it's in its pilot.`}
      />
      <Stop
        id="across"
        stop="india"
        side="left"
        eyebrow="India, where it starts"
        title="Gaming GPUs sleep most of the night."
        text={
          <p>
            Each point stands for a laptop like our hosts&apos;: an RTX GPU that sits idle while its owner
            sleeps, studies or works. When a renter books, one of them wakes.
          </p>
        }
        figure={<div className="jr-glow" />}
      />
      <Stop
        id="book"
        stop="city"
        side="right"
        eyebrow="01 · A renter books"
        title="You ask for a GPU. A laptop in Bengaluru answers."
        text={
          <>
            <p>
              Pick what to run and the GPU memory it needs, and set a cap on what you&apos;ll spend. A laptop
              that fits takes the job, and you pay for the minutes it runs.
            </p>
            <p className="mt-4 text-small text-ink-subtle">What you can run:</p>
            <ul className="mt-2 flex flex-wrap gap-2">
              {context.services.map((service) => (
                <li
                  key={service.id}
                  className="rounded-full border border-hairline bg-surface-1 px-2 text-small text-ink-muted"
                >
                  {service.name}
                </li>
              ))}
            </ul>
          </>
        }
        panel={<BookingPanel />}
        figure={<div className="jr-glow" />}
      />
      <Stop
        id="host-laptop"
        stop="laptop"
        side="left"
        eyebrow="02 · The host's laptop"
        title="An RTX laptop, plugged in and idle."
        text={
          <p>
            Its owner set a price and the hours it&apos;s free, then went to bed. The lid is closed; the GPU
            is waiting.
          </p>
        }
        panel={<PricePanel />}
        figure={<LaptopFigure open={false} />}
      />
      <Stop
        id="runs"
        stop="open"
        side="right"
        eyebrow="03 · Your job runs"
        title="The lid opens. The GPU wakes. Your logs stream back."
        text={
          <p>
            You watch it live from your browser: the time, what it has cost against your cap, the loss and the
            log, line by line.
          </p>
        }
        panel={<SessionPanel />}
        figure={<LaptopFigure open />}
      />
      <Layers
        id="sealed"
        eyebrow="04 · Sealed, layer by layer"
        title="Your job runs inside five layers."
        note="A host owns the laptop. Don't send truly secret data to community hosts."
      />
      <Stop
        id="hosts"
        stop="host"
        side="right"
        eyebrow="05 · Hosts"
        title="It's always night somewhere. Laptops earn while their owners sleep."
        text={
          <p>
            Hosts set their price and keep {HOST_SHARE}% of what renters pay. Hosting opens after our safety
            tests on real Windows laptops.
          </p>
        }
        panel={<EarningsPanel />}
        figure={<div className="jr-glow" />}
      />
      <div className="jr-rest" data-stop="rest" data-steps={2}>
        <PriceCards id="pick" apiUrl={context.apiUrl} typical={context.typical} title="Pick a GPU" />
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
