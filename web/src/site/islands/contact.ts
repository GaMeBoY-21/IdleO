/**
 * The Contact page's form (ADR 0037, ADR 0106): fills the topics from GET /v1/public/contact, shows what the chosen one
 * needs (every field is in the page's HTML, marked with its topics), then sends to POST /v1/support/tickets with no
 * sign-in, with how long the page has been open and the hidden field a machine fills, and says what happened: the
 * message's number, or why not. The browser checks the fields and says so beside them. The grievance officer's block is
 * src/site/islands/grievance.ts.
 */
import { say } from "virtual:words";
import { brand } from "@/brand/brand";
import { contact } from "./grievance";

const form = document.querySelector<HTMLFormElement>("[data-contact]");

if (form) {
  const api = form.dataset.api ?? "";
  const topic = form.querySelector<HTMLSelectElement>('[name="topic"]')!;
  const outcome = form.querySelector<HTMLElement>('[data-role="outcome"]')!;
  const button = form.querySelector<HTMLButtonElement>('button[type="submit"]')!;
  // What a bug report adds, shown before it's sent. Never a cookie or anything typed.
  const context = {
    site: "website",
    page: document.referrer && new URL(document.referrer).pathname,
    appVersion: import.meta.env.IDLEO_RELEASE,
    browser: navigator.userAgent,
    windowSize: `${innerWidth}x${innerHeight}`,
    language: navigator.language,
  };
  form.querySelector('[data-role="details"]')!.textContent = Object.values(context).join(" · ");

  const show = () => {
    for (const part of form.querySelectorAll<HTMLElement>("[data-for]")) {
      part.hidden = !part.dataset.for!.split(" ").includes(topic.value || "-");
    }
  };
  topic.onchange = show;

  void contact(api).then((details) => {
    for (const option of details?.topics ?? []) {
      topic.add(new Option(say(option.label), option.code));
    }
  });

  // One key for the message as it stands, so sending again after a lost answer makes one ticket.
  let key = "";
  form.oninput = () => (key = "");

  const tell = (text: string, failed = true) => {
    outcome.textContent = say(text);
    outcome.classList.toggle("text-danger", failed);
  };

  form.onsubmit = (event) => {
    event.preventDefault();
    // Every field here is text: the form takes no file.
    const sent = Object.fromEntries(new FormData(form)) as Record<string, string>;
    button.disabled = true;
    key ||= crypto.randomUUID();
    tell("Sending…", false);
    void fetch(`${api}/v1/support/tickets`, {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": key },
      body: JSON.stringify({
        ...sent,
        // How long the page has been open.
        elapsedMs: Math.round(performance.now()),
        // Read only when the topic is a bug's.
        bug: { ...sent, context: sent.details && context },
      }),
    })
      .then(async (response) => {
        const body = (await response.json().catch(() => ({}))) as { number?: number };
        if (body.number) {
          key = "";
          form.reset();
          show();
          // Nothing is said of a confirmation: one isn't always sent (ADR 0105).
          tell(`Sent as #${body.number}. We answer by email.`, false);
        } else if (response.status === 429 || response.status === 422) {
          tell("Too quick, or too many. Wait a moment, then send again.");
        } else {
          tell("We couldn't send that. Check your email address.");
        }
      })
      .catch(() => tell(`Couldn't reach ${brand.name}. Try again soon.`))
      .finally(() => {
        button.disabled = false;
      });
  };
}
