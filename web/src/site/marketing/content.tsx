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
    steps: [
      {
        title: "Choose what to run",
        text: (
          <span className="flex flex-wrap gap-2">
            {services.map((service) => (
              <span
                key={service.id}
                className="rounded-full border border-hairline bg-surface-1 px-2 text-small text-ink-muted"
              >
                {service.name}
              </span>
            ))}
          </span>
        ),
        panel: 0,
      },
      { title: "Request a GPU", text: "You see the price range first.", panel: 0 },
      { title: "Watch it run", panel: 1 },
      { title: "Download your results", panel: 2 },
    ],
    panels: [<BookingPanel key="booking" />, <SessionPanel key="session" />, <ResultsPanel key="results" />],
  };
}

/** The host's path, in four steps; hosting opens after the safety tests, as the page's first lines say. */
export const HOST_PATH: StoryPath = {
  id: "hosts",
  steps: [
    { title: "Install the Windows app", text: "It checks your laptop can host.", panel: 0 },
    { title: "Set your price", text: "It pauses itself when you play.", panel: 1 },
    { title: "Earn by the minute", panel: 2 },
    { title: "Get paid weekly", text: "Once the paid pilot starts.", panel: 2 },
  ],
  panels: [<SetupPanel key="setup" />, <PricePanel key="price" />, <EarningsPanel key="earnings" />],
};

/** What renters ask first. */
export const RENTER_QUESTIONS: readonly Question[] = [
  {
    question: "Do you give me a model?",
    answer: "No. You bring your own model, data and code.",
  },
  {
    question: "What am I charged?",
    answer: "The minutes your session ran, never more than your cap. If it never runs, nothing.",
  },
  {
    question: "What if the laptop's owner comes back?",
    answer: "Your job saves a checkpoint and moves to another laptop. Lost time isn't charged.",
  },
];

/** The host's questions, in the website's few words. */
export const HOST_QUESTIONS_SHORT: readonly Question[] = HOST_QUESTIONS.map(({ question, short }) => ({
  question,
  answer: short,
}));

/** The home page's questions: the renter's, then how hosts are paid. */
export const HOME_QUESTIONS: readonly Question[] = [
  ...RENTER_QUESTIONS,
  {
    question: "How do hosts get paid?",
    answer: "Weekly, once the paid pilot starts. Until then earnings are counted, not paid.",
  },
];
