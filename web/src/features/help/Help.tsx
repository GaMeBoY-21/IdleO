import { formatCount } from "@/lib/region";
import { ChevronRight } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { SectionHeader } from "@/components/ui/Headers";
import { Link, useSearch } from "wouter";
import { useMe } from "@/api/queries";
import { ApiError, lastProblem } from "@/api/errors";
import { useContact, useOpenTicket, useTickets, type NewTicket, type SupportTicket } from "@/api/support";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Select, Switch, TextArea } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { config } from "@/config";
import { MAX_MESSAGE, ticketNumber, ticketStatus, TOPIC_LINKS } from "@/lib/support";
import { formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { useHelpSubjects } from "@site/help";
import { Attach, type Attached } from "./Attach";

const ROW = "flex min-h-14 items-center gap-2 py-2";
/** The topics that can be about one of the person's sessions or laptops. */
const ABOUT = ["", "session", "money", "hosting", "report", "bug"];

/**
 * Account → Help (ADR 0037): a message to us, about one of the person's sessions or machines if they like, and every
 * message they've sent with where it stands. Answers come by email and are read and answered here.
 */
export function Help() {
  useTitle("Help");
  const painted = useAfterPaint();
  const tickets = useTickets(painted);
  const since = staleSince(tickets);

  return (
    <AccountFrame
      trail={[{ label: "Account", href: "/account/" }]}
      title="Help"
      className="xl:cols-form xl:grid xl:items-start xl:gap-x-12"
    >
      {since !== null && (
        <div className="xl:col-span-2">
          <StaleNotice updatedAt={since} />
        </div>
      )}
      <section aria-labelledby="write-title" className="flex flex-col gap-4">
        <SectionHeader id="write-title">Send us a message</SectionHeader>
        <TicketForm painted={painted} />
      </section>
      <section aria-labelledby="sent-title" className="flex flex-col gap-2">
        <SectionHeader id="sent-title">Your messages</SectionHeader>
        <p className="text-small text-ink-subtle">
          A person reads every message. We email you when we answer, and you can reply here.
        </p>
        {tickets.data ? (
          tickets.data.tickets.length === 0 ? (
            <p data-testid="empty" className="border-y border-hairline py-4 text-small">
              No messages yet
            </p>
          ) : (
            <ul className="flex flex-col divide-y divide-hairline border-y border-hairline">
              {tickets.data.tickets.map((ticket) => (
                <TicketRow key={ticket.id} ticket={ticket} />
              ))}
            </ul>
          )
        ) : tickets.isError ? (
          <ErrorState
            error={tickets.error}
            what="your messages"
            onRetry={() => void tickets.refetch()}
            retrying={tickets.isFetching}
          />
        ) : (
          <div
            className="flex flex-col divide-y divide-hairline border-y border-hairline"
            role="status"
            aria-label="Loading your messages"
          >
            {[0, 1].map((key) => (
              <div key={key} className={ROW}>
                <div className="flex flex-1 flex-col gap-1">
                  <SkeletonLine size="body" width="w-1/2" />
                  <SkeletonLine size="small" width="w-2/3" />
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    </AccountFrame>
  );
}

function TicketRow({ ticket }: { ticket: SupportTicket }) {
  const contact = useContact();
  const topic =
    contact.data?.topics.find((candidate) => candidate.code === ticket.topic)?.label ?? ticket.topic;
  return (
    <li>
      <Link href={`/account/help/ticket/?id=${ticket.id}`} className={`${ROW} hover:bg-surface-2`}>
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="text-body font-medium">
            {ticketNumber(ticket.number)} · {ticket.subject ?? topic}
          </p>
          <p className="text-small text-ink-subtle">
            {ticketStatus(ticket)} · sent {formatDay(ticket.createdAt)}
          </p>
        </div>
        <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
      </Link>
    </li>
  );
}

/**
 * What a bug report adds to the person's words, shown to them before it's sent (ADR 0106): never a cookie, a token,
 * anything typed into a form or a console's log.
 */
function bugContext(page: string) {
  return {
    site: config.site,
    page,
    appVersion: config.release,
    browser: navigator.userAgent,
    system: navigator.platform,
    windowSize: `${innerWidth}x${innerHeight}`,
    language: navigator.language,
    errorType: lastProblem?.errorType ?? null,
    traceId: typeof lastProblem?.traceId === "string" ? lastProblem.traceId : null,
  };
}

/** The form: its fields are drawn whole from the start, so what arrives (the topics, the address) moves nothing. */
function TicketForm({ painted }: { painted: boolean }) {
  // When the form appeared: a message sent within seconds of it isn't a person's (the server's check, Tickets).
  const opened = useRef(0);
  const attempt = useRef<{ words: string; key: string } | null>(null);
  useEffect(() => {
    opened.current = Date.now();
  }, []);
  // "Report this" and "Report a bug" bring the page they were pressed on.
  const reported = new URLSearchParams(useSearch()).get("bug");
  const me = useMe();
  const contact = useContact(painted);
  const subjects = useHelpSubjects(painted);
  const send = useOpenTicket();
  const [topic, setTopic] = useState(reported === null ? "" : "bug");
  const [about, setAbout] = useState("");
  const [subject, setSubject] = useState("");
  const [organisation, setOrganisation] = useState("");
  const [message, setMessage] = useState("");
  const [expected, setExpected] = useState("");
  const [steps, setSteps] = useState("");
  const [stops, setStops] = useState("");
  const [details, setDetails] = useState(true);
  const [attached, setAttached] = useState<Attached[]>([]);
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const [missing, setMissing] = useState(false);
  const address = replyTo ?? me.data?.email ?? "";
  const bug = topic === "bug";
  const context = bug ? bugContext(reported ?? location.pathname) : null;
  const refused = send.error instanceof ApiError ? send.error.errors : [];
  const refusedFor = (field: string) => refused.find((each) => each.field === field)?.detail;

  const submit = () => {
    if (topic === "" || message.trim() === "" || address.trim() === "") {
      setMissing(true);
      return;
    }
    setMissing(false);
    const [kind, id] = ABOUT.includes(topic) ? about.split(":") : [];
    const written: Omit<NewTicket, "elapsedMs"> = {
      topic,
      message: message.trim(),
      replyTo: address.trim(),
      sessionId: kind === "session" ? (id ?? null) : null,
      hostId: kind === "host" ? (id ?? null) : null,
      website: "",
      subject: subject.trim() || null,
      organisation: topic === "business" ? organisation.trim() || null : null,
      attachments: attached.map((file) => file.id),
      bug: bug
        ? {
            expected: expected.trim() || null,
            steps: steps.trim() || null,
            stops: (stops || null) as "blocked" | "workaround" | "small" | null,
            context: details ? context : null,
          }
        : null,
    };
    // The window's size may change between tries: it's the same message all the same.
    const words = JSON.stringify({ ...written, bug: written.bug && { ...written.bug, context: details } });
    if (attempt.current?.words !== words) {
      attempt.current = { words, key: crypto.randomUUID() };
    }
    send.mutate(
      {
        body: { ...written, elapsedMs: Date.now() - opened.current },
        idempotencyKey: attempt.current.key,
      },
      {
        onSuccess: () => {
          attempt.current = null;
          setMessage("");
          setAbout("");
          setSubject("");
          setExpected("");
          setSteps("");
          setStops("");
          setAttached([]);
        },
      },
    );
  };

  const sessionList = subjects.sessions;
  const hostList = subjects.machines;
  const links = TOPIC_LINKS[topic] ?? [];
  return (
    <form
      noValidate
      className="flex flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
        <Select
          label="What it's about"
          data-testid="topic"
          value={topic}
          disabled={!contact.data}
          aria-busy={contact.isPending || undefined}
          title={contact.isPending ? "Loading what to choose from…" : undefined}
          onChange={(event) => setTopic(event.target.value)}
          error={
            contact.isError
              ? "We couldn't load what to choose from. Open this page again in a moment."
              : missing && topic === ""
                ? "Choose what it's about."
                : refusedFor("topic")
          }
        >
          <option value="">{contact.isPending ? "Loading what to choose from…" : "Choose…"}</option>
          {contact.data?.topics.map((option) => (
            <option key={option.code} value={option.code}>
              {option.label}
            </option>
          ))}
        </Select>
        {ABOUT.includes(topic) && (
          <Select
            label="Which session or laptop (if any)"
            value={about}
            onChange={(event) => setAbout(event.target.value)}
            error={refusedFor("sessionId") ?? refusedFor("hostId")}
          >
            <option value="">None in particular</option>
            {sessionList.length > 0 && (
              <optgroup label="Your sessions">
                {sessionList.map((session) => (
                  <option key={session.id} value={`session:${session.id}`}>
                    {session.label}
                  </option>
                ))}
              </optgroup>
            )}
            {hostList.length > 0 && (
              <optgroup label="Your laptops">
                {hostList.map((host) => (
                  <option key={host.id} value={`host:${host.id}`}>
                    {host.label}
                  </option>
                ))}
              </optgroup>
            )}
          </Select>
        )}
      </div>
      {(topic === "session" || topic === "money") && about.startsWith("session:") && (
        <p className="text-small">
          For a problem with this session,{" "}
          <Link href={`/session/?id=${about.slice("session:".length)}`} className="underline">
            open it and choose Report a problem
          </Link>
          : it reaches us with the session's record.
        </p>
      )}
      {links.length > 0 && (
        <ul className="flex flex-col gap-1 text-small" data-testid="topic-links">
          {links.map(([label, path]) => (
            <li key={path}>
              <a href={`${config.siteUrl}${path}`} className="underline" target="_blank" rel="noreferrer">
                {label}
              </a>
            </li>
          ))}
        </ul>
      )}
      <Field
        label="Subject, if you like"
        maxLength={120}
        value={subject}
        onChange={(event) => setSubject(event.target.value)}
      />
      {topic === "business" && (
        <Field
          label="Your organisation"
          autoComplete="organization"
          maxLength={120}
          value={organisation}
          onChange={(event) => setOrganisation(event.target.value)}
        />
      )}
      <TextArea
        label={bug ? "What happened?" : "Your message"}
        data-testid="message"
        maxLength={MAX_MESSAGE}
        value={message}
        onChange={(event) => setMessage(event.target.value)}
        error={missing && message.trim() === "" ? "Write your message." : refusedFor("message")}
        hint={`${formatCount(message.length)} of ${formatCount(MAX_MESSAGE)} characters`}
      />
      {bug && context && (
        <>
          <TextArea
            label="What did you expect?"
            data-testid="expected"
            rows={2}
            maxLength={2000}
            value={expected}
            onChange={(event) => setExpected(event.target.value)}
          />
          <TextArea
            label="Steps to see it again, if you know them"
            data-testid="steps"
            rows={2}
            maxLength={2000}
            value={steps}
            onChange={(event) => setSteps(event.target.value)}
          />
          <Select
            label="Does it stop you?"
            data-testid="stops"
            value={stops}
            onChange={(event) => setStops(event.target.value)}
          >
            <option value="">Choose…</option>
            <option value="blocked">I can't go on</option>
            <option value="workaround">I can get round it</option>
            <option value="small">It's small</option>
          </Select>
          <Switch
            label="Send these details with it"
            data-testid="details"
            checked={details}
            onChange={(event) => setDetails(event.target.checked)}
            hint={details ? Object.values(context).filter(Boolean).join(" · ") : undefined}
          />
        </>
      )}
      <Attach attached={attached} onChange={setAttached} error={refusedFor("attachments")} />
      <Field
        label="Where we answer"
        data-testid="reply-to"
        type="email"
        autoComplete="email"
        value={address}
        onChange={(event) => setReplyTo(event.target.value)}
        error={missing && address.trim() === "" ? "Give an email address." : refusedFor("replyTo")}
      />
      <div className="flex flex-row-reverse items-center justify-between gap-4">
        <Button type="submit" data-testid="send" busy={send.isPending}>
          Send
        </Button>
        <p
          role="status"
          data-testid="sent"
          className={send.isError ? "text-small text-danger" : "text-small"}
        >
          {send.isSuccess
            ? send.data.emailComing
              ? `Sent as ${ticketNumber(send.data.number)}. We'll email you to say we have it.`
              : `Sent as ${ticketNumber(send.data.number)}. Keep that number: we answer by email.`
            : send.isError
              ? problemMessage(send.error)
              : ""}
        </p>
      </div>
    </form>
  );
}
