import { COMMISSION_PERCENT } from "@/lib/hosting";
import type { ServiceInfo } from "../context";
import { HOST_QUESTIONS } from "../host-questions";
import { BookingPanel, EarningsPanel, PricePanel, ResultsPanel, SessionPanel, SetupPanel } from "./panels";
import type { Question, StoryPath } from "./sections";

/** What a host keeps of what renters pay, in percent. */
export const HOST_SHARE = 100 - COMMISSION_PERCENT;

/** The renter's path, in four steps, the first naming what can be run (from the catalog). */
export function renterPath(services: ServiceInfo[]): StoryPath {
  return {
    id: "renters",
    eyebrow: "For renters",
    title: "Your job, on someone's idle RTX.",
    steps: [
      {
        title: "Choose what to run",
        text: (
          <>
            <span className="block">What you can run:</span>
            <span className="mt-2 flex flex-wrap gap-2">
              {services.map((service) => (
                <span
                  key={service.id}
                  className="rounded-full border border-hairline bg-surface-1 px-2 text-small text-ink-muted"
                >
                  {service.name}
                </span>
              ))}
            </span>
          </>
        ),
        panel: 0,
      },
      {
        title: "Request a GPU",
        text: "We find the best free GPU that fits, the way a ride app finds a car. You see the price range before you ask.",
        panel: 0,
      },
      {
        title: "Watch it run",
        text: "Its log, its cost so far and its checkpoints, live. It never passes the cap you set.",
        panel: 1,
      },
      {
        title: "Download your results",
        text: "You pay for the minutes it ran. If a laptop drops out, the time it lost is given back.",
        panel: 2,
      },
    ],
    panels: [<BookingPanel key="booking" />, <SessionPanel key="session" />, <ResultsPanel key="results" />],
  };
}

/** The host's path, in four steps; hosting opens after the safety tests, so it says what hosting will do. */
export const HOST_PATH: StoryPath = {
  id: "hosts",
  eyebrow: "For hosts",
  title: "Your laptop earns while you're away.",
  steps: [
    {
      title: "Install the Windows app",
      text: "It checks the laptop can host: Windows, the RTX card, the sandbox. Then you approve it on the host site.",
      panel: 0,
    },
    {
      title: "Set your price",
      text: `You choose what an hour costs and keep ${HOST_SHARE}% of it. It pauses itself when you play.`,
      panel: 1,
    },
    {
      title: "Earn by the minute",
      text: "Every minute a renter's job runs counts, and you see it as it does.",
      panel: 2,
    },
    {
      title: "Get paid weekly",
      text: "To the UPI ID you verified in India, once payouts start with the paid pilot. Until then earnings are counted.",
      panel: 2,
    },
  ],
  panels: [<SetupPanel key="setup" />, <PricePanel key="price" />, <EarningsPanel key="earnings" />],
};

/** What renters ask first. */
export const RENTER_QUESTIONS: readonly Question[] = [
  {
    question: "Do you give me a model?",
    answer:
      "No. You bring your own model, data and code. We provide the GPU and the sealed space it runs in.",
  },
  {
    question: "What am I charged?",
    answer:
      "The minutes your session ran, by the minute, in your wallet's currency. When you ask for a GPU we set aside up to 30 minutes of its price; it's released as your session settles, and it never passes the cap you set. If it never runs, nothing is charged.",
  },
  {
    question: "What if the laptop's owner comes back?",
    answer: "Your job saves a checkpoint and moves to another laptop. You aren't charged for lost time.",
  },
  {
    question: "Should I send secret data?",
    answer:
      "A host owns the laptop the job runs on. The sandbox keeps the job apart, but don't send truly secret data to community hosts.",
  },
];

/** The home page's questions: the renter's, then how hosts are paid. */
export const HOME_QUESTIONS: readonly Question[] = [
  ...RENTER_QUESTIONS,
  {
    question: "How do hosts get paid?",
    answer:
      "Weekly, in India to the UPI ID they verified, after a short window for renters to report a problem. Payouts start with the paid pilot; until then earnings are counted.",
  },
  HOST_QUESTIONS[0],
];
