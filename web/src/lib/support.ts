/**
 * What a ticket's status says (ADR 0037), in the person's words, and the limits the server applies to a message, so the
 * form says them before sending: 5,000 characters, and a few seconds on the page (a machine sends at once).
 */
export const STATUS_WORDS: Record<string, string> = {
  open: "Open: we'll answer soon",
  waiting: "We've answered: waiting for you",
  resolved: "Resolved",
};

/** A bug report says where the bug stands instead, in four words a person can act on (ADR 0106). */
const PROGRESS_WORDS: Record<string, string> = {
  received: "Received",
  working: "We're on it",
  fixed: "Fixed",
  closed: "Closed",
};

export const ticketStatus = (ticket: { status: string; progress?: string | null }) =>
  (ticket.progress ? PROGRESS_WORDS[ticket.progress] : STATUS_WORDS[ticket.status]) ?? ticket.status;

export const MAX_MESSAGE = 5000;

/** The server refuses a message sent within this of the page opening (Tickets.TOO_FAST). */
export const MIN_ELAPSED_MS = 3000;

/** "#1042". */
export const ticketNumber = (number: number) => `#${number}`;

const answer = (question: string) => `/docs/faq/#${question}`;

/**
 * Where to look before writing, at most three for a topic (ADR 0106): paths of the website, the one list for its Contact
 * page and the app's Help form. A test holds each to a page and a heading that exist.
 */
export const TOPIC_LINKS: Record<string, readonly (readonly [label: string, path: string])[]> = {
  session: [
    ["What if the host's laptop goes offline?", answer("what-if-the-host-s-laptop-goes-offline")],
    ["How are the minutes counted?", answer("how-are-the-minutes-counted")],
    ["When a session ends", "/docs/when-a-session-ends/"],
  ],
  money: [
    ["What is the hold?", answer("what-is-the-hold")],
    ["How are the minutes counted?", answer("how-are-the-minutes-counted")],
    ["Can I get my money back?", answer("something-went-wrong-can-i-get-my-money-back")],
  ],
  hosting: [
    ["How do hosts get paid?", answer("how-do-hosts-get-paid")],
    ["The host guide", "/docs/hosting/"],
  ],
  account: [["Why do I need an invite code?", answer("why-do-i-need-an-invite-code")]],
  privacy: [
    ["Privacy", "/privacy/"],
    ["Who can see my files and results?", answer("who-can-see-my-files-and-results")],
  ],
  report: [["Is it safe to run my code?", answer("is-it-safe-to-run-my-code-on-a-stranger-s-laptop")]],
  grievance: [["Privacy", "/privacy/"]],
  bug: [["FAQ", "/docs/faq/"]],
  idea: [],
  business: [
    ["Pricing", "/pricing/"],
    ["Using it without the website", answer("can-i-use-it-without-the-website")],
  ],
  security: [["How we handle security reports", "/security/"]],
};
