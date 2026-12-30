import { MAX_MESSAGE, TOPIC_LINKS } from "@/lib/support";
import { FAQ, SECURITY } from "../paths";
import { band, field, fieldLabel, heading, lede, link, pageHead, primaryButton } from "../ui";

/**
 * Contact (ADR 0037, web/DESIGN.md "Forms"): a message to us, from anyone, signed in or not, answered by email; and beside
 * it where else to look and the grievance officer the law asks for, read from the control plane's configuration. The
 * form is plain HTML that works with the island (src/site/islands/contact.ts), which sends it and says what happened. A
 * hidden field and the time since the page opened tell a person from a machine; no captcha service sees anyone.
 */
export function Contact({ apiUrl }: { apiUrl: string | null }) {
  return (
    <>
      <div className={pageHead}>
        <h1 className={heading}>Contact</h1>
        <p className={lede}>
          Write to us about anything: a session, your money, hosting, your account, your data, a bug, an idea,
          or a problem with someone. A person reads every message and answers by email.
        </p>
      </div>
      <div className={`${band} contact`}>
        <form className="flex flex-col gap-6" data-contact="" data-api={apiUrl ?? ""}>
          <div className="grid grid-cols-1 gap-6 md:grid-cols-2">
            <label className={fieldLabel}>
              What it&apos;s about
              <select id="contact-topic" name="topic" className={field} required defaultValue="">
                <option value="">Choose…</option>
              </select>
            </label>
            <label className={fieldLabel}>
              Your email, for our answer
              <input
                id="contact-reply"
                name="replyTo"
                type="email"
                autoComplete="email"
                required
                className={field}
              />
            </label>
          </div>
          <div data-for="session money" hidden>
            <p className={hint}>Signed in? Open the session in the app and choose Report a problem.</p>
          </div>
          {Object.entries(TOPIC_LINKS).map(([topic, links]) => (
            <div key={topic} data-for={topic} hidden>
              <ul className={hint}>
                {links.map(([label, path]) => (
                  <li key={path}>
                    <a href={path} className={link}>
                      {label}
                    </a>
                  </li>
                ))}
              </ul>
            </div>
          ))}
          <div className="grid grid-cols-1 gap-6 md:grid-cols-2">
            <label className={fieldLabel}>
              Your name, if you like
              <input name="name" autoComplete="name" maxLength={80} className={field} />
            </label>
            <label className={fieldLabel}>
              Subject, if you like
              <input name="subject" maxLength={120} className={field} />
            </label>
          </div>
          <div data-for="business" hidden>
            <label className={fieldLabel}>
              Your organisation
              <input name="organisation" autoComplete="organization" maxLength={120} className={field} />
            </label>
          </div>
          <label className={fieldLabel}>
            <span data-for="- session money hosting account privacy report grievance idea business security">
              Your message
            </span>
            <span data-for="bug" hidden>
              What happened?
            </span>
            <textarea
              id="contact-message"
              name="message"
              rows={5}
              maxLength={MAX_MESSAGE}
              required
              className={`${field} py-2`}
            />
          </label>
          <div data-for="bug" hidden>
            <div className="flex flex-col gap-6">
              <label className={fieldLabel}>
                What did you expect?
                <textarea name="expected" rows={2} maxLength={2000} className={`${field} py-2`} />
              </label>
              <label className={fieldLabel}>
                Steps to see it again, if you know them
                <textarea name="steps" rows={2} maxLength={2000} className={`${field} py-2`} />
              </label>
              <label className={fieldLabel}>
                Does it stop you?
                <select name="stops" className={field} defaultValue="">
                  <option value="">Choose…</option>
                  <option value="blocked">I can&apos;t go on</option>
                  <option value="workaround">I can get round it</option>
                  <option value="small">It&apos;s small</option>
                </select>
              </label>
              <label className="flex gap-2 text-small text-ink">
                <input name="details" type="checkbox" defaultChecked />
                <span>
                  Send these details with it: <span data-role="details" className="text-ink-subtle" />
                </span>
              </label>
            </div>
          </div>
          {/* People never see this; a machine that fills every field does. */}
          <div aria-hidden="true" className="hidden">
            <label htmlFor="contact-website">Website</label>
            <input id="contact-website" name="website" type="text" tabIndex={-1} autoComplete="off" />
          </div>
          <div className="flex items-center justify-between gap-6">
            <p role="status" data-role="outcome" className="text-small" />
            <button type="submit" className={`${primaryButton} shrink-0`}>
              Send
            </button>
          </div>
        </form>
        <div className="flex flex-col gap-8 text-small text-ink-subtle">
          <div className="flex flex-col gap-2">
            <h2 className="text-card text-ink">Quicker answers</h2>
            <p>
              The{" "}
              <a href={FAQ} className={link}>
                FAQ
              </a>{" "}
              answers most questions about cost, refunds and who can see what. Found a security problem? See{" "}
              <a href={SECURITY} className={link}>
                Security
              </a>
              .
            </p>
          </div>
          <Grievance apiUrl={apiUrl} />
        </div>
      </div>
    </>
  );
}

const hint = "text-small text-ink-subtle";

/**
 * The grievance officer (ADR 0037): name, email and postal address from the control plane's configuration, filled in
 * by src/site/islands/grievance.ts. Until they arrive the block holds their room, so nothing moves.
 */
export function Grievance({ apiUrl }: { apiUrl: string | null }) {
  return (
    <section
      id="grievance"
      className="officer flex flex-col gap-1 text-small"
      data-grievance=""
      data-api={apiUrl ?? ""}
    >
      <h2 className="text-card text-ink">Grievance officer</h2>
      <p className="mb-1 text-ink-subtle">For a complaint about how we handle your data, write to:</p>
      <p className="min-h-5 font-medium text-ink" data-role="name" />
      <p className="min-h-5 text-ink-muted" data-role="email" />
      <p className="min-h-5 text-ink-muted whitespace-pre-line" data-role="address" />
      <p className="mt-1 min-h-10 text-ink-subtle" data-role="days" />
    </section>
  );
}
