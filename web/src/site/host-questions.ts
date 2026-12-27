import { COMMISSION_PERCENT } from "@/lib/hosting";

/**
 * What a host asks first, answered plainly (ADR 0058), one list: in full in the host site's Help, and in the website's few
 * words (`short`) on the earn page.
 */
export const HOST_QUESTIONS = [
  {
    question: "What can a renter's job see on my laptop?",
    answer:
      "Its own scratch space, and nothing else: none of your folders, no administrator rights, no way onto your home network. Hosting opens once our safety tests on real laptops pass.",
    short: "Nothing of yours: no folders, no accounts, no home network.",
  },
  {
    question: "What do renters see about me?",
    answer:
      "Your laptop's hardware, never you. Renters pick a GPU from a list, with its speed, processor, memory, free disk, internet speed, reliability, price and rating. They see its country only when at least 3 laptops there are listed, and never your name, username, email, city or address.",
    short: "Your laptop's hardware, price and sometimes its country. Never who you are.",
  },
  {
    question: "What will I earn?",
    answer: `You keep ${100 - COMMISSION_PERCENT}% of what renters pay for the minutes your laptop ran their jobs. How much it's rented depends on demand, which may be low at first, so any estimate is arithmetic on what you choose, never a promise.`,
    short: `${100 - COMMISSION_PERCENT}% of what renters pay. How much depends on demand, which may be low at first.`,
  },
  {
    question: "Can I still play on it?",
    answer:
      "Yes. The app will pause the moment you use the laptop or start a game, and a job running then stops after saving a checkpoint.",
    short: "Yes. It pauses the moment you use it.",
  },
  {
    question: "What about tax?",
    answer:
      "Payouts, once they start with the paid pilot, carry the tax deducted at source the law asks for, shown on every payout; the year's statement downloads from the host site.",
    short: "What the law deducts is shown on every payout, once payouts start.",
  },
] as const;
