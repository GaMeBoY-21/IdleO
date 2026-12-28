import { COMMISSION_PERCENT } from "@/lib/hosting";
import { HOST_QUESTIONS } from "../host-questions";
import { EarningsPanel, GpusPanel, PricePanel, ResultsPanel, SessionPanel, SetupPanel } from "./panels";
import type { Question, Step } from "./sections";

/** What a host keeps of what renters pay, in percent. */
export const HOST_SHARE = 100 - COMMISSION_PERCENT;

/** The renter's path, in three steps. */
export const RENTER_STEPS: Step[] = [
  {
    title: "Pick a GPU",
    text: "See each one's memory, speed and price, and rent the one you choose.",
    panel: <GpusPanel />,
  },
  {
    title: "Bring your code",
    text: "Your model or your project, and the most it may cost. Watch it run.",
    panel: <SessionPanel />,
  },
  {
    title: "Get your results",
    text: "You pay for the minutes it ran, never past your cap.",
    panel: <ResultsPanel />,
  },
];

/** The host's path, in three steps; hosting is by invite until the safety tests are done, as the page's first lines say. */
export const HOST_STEPS: Step[] = [
  {
    title: "Install the Windows app",
    text: "It checks your laptop can host, and links it to your account.",
    panel: <SetupPanel />,
  },
  { title: "Set your price", text: "It pauses itself when you play.", panel: <PricePanel /> },
  {
    title: "Earn by the minute",
    text: "Paid weekly, once the paid pilot starts.",
    panel: <EarningsPanel />,
  },
];

/** Where hosting is today, said once on the home page and once on Earn. */
export const HOSTING_TODAY = "Hosting is by invite for now, and opens to everyone after our safety tests.";

/** What renting takes today, from the terms: said wherever a page asks someone to start. */
export const RENTING_TODAY = "Free credit during the pilot. You need an invite code.";

/** What renters ask first. */
export const RENTER_QUESTIONS: readonly Question[] = [
  {
    question: "Do you give me a model?",
    answer: "No. You bring your own model, data and code.",
  },
  {
    question: "What am I charged?",
    answer:
      "The minutes that both our server and the laptop's app saw it run, never more than your cap. If it never runs, nothing.",
  },
  {
    question: "What if the laptop's owner comes back?",
    answer:
      "Your job is asked to save, then moves to a similar laptop at the same price or less, or stops there if you'd rather. If it saves checkpoints, it carries on from the last one; if it doesn't, it starts again only when that does no harm. Lost time isn't charged.",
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
