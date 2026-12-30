import { formatCount } from "@/lib/region";
import { ChevronRight } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { SectionHeader } from "@/components/ui/Headers";
import { Link } from "wouter";
import { useMe } from "@/api/queries";
import { useContact, useOpenTicket, useTickets, type SupportTicket } from "@/api/support";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { Select, TextArea } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { MAX_MESSAGE, STATUS_WORDS, ticketNumber } from "@/lib/support";
import { formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { useHelpSubjects } from "@site/help";

const ROW = "flex min-h-14 items-center gap-2 py-2";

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
            {ticketNumber(ticket.number)} · {topic}
          </p>
          <p className="text-small text-ink-subtle">
            {STATUS_WORDS[ticket.status] ?? ticket.status} · sent {formatDay(ticket.createdAt)}
          </p>
        </div>
        <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-ink-subtle" strokeWidth={1.75} />
      </Link>
    </li>
  );
}

/** The form: its fields are drawn whole from the start, so what arrives (the topics, the address) moves nothing. */
function TicketForm({ painted }: { painted: boolean }) {
  // When the form appeared: a message sent within seconds of it isn't a person's (the server's check, Tickets).
  const opened = useRef(0);
  const attempt = useRef<{ words: string; key: string } | null>(null);
  useEffect(() => {
    opened.current = Date.now();
  }, []);
  const me = useMe();
  const contact = useContact(painted);
  const subjects = useHelpSubjects(painted);
  const send = useOpenTicket();
  const [topic, setTopic] = useState("");
  const [about, setAbout] = useState("");
  const [message, setMessage] = useState("");
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const [missing, setMissing] = useState(false);
  const address = replyTo ?? me.data?.email ?? "";

  const submit = () => {
    if (topic === "" || message.trim() === "" || address.trim() === "") {
      setMissing(true);
      return;
    }
    setMissing(false);
    const [kind, id] = about.split(":");
    const written = {
      topic,
      message: message.trim(),
      replyTo: address.trim(),
      sessionId: kind === "session" ? id : null,
      hostId: kind === "host" ? id : null,
      website: "",
    };
    const words = JSON.stringify(written);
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
        },
      },
    );
  };

  const sessionList = subjects.sessions;
  const hostList = subjects.machines;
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
                : undefined
          }
        >
          <option value="">{contact.isPending ? "Loading what to choose from…" : "Choose…"}</option>
          {contact.data?.topics.map((option) => (
            <option key={option.code} value={option.code}>
              {option.label}
            </option>
          ))}
        </Select>
        <Select
          label="Which session or laptop (if any)"
          value={about}
          onChange={(event) => setAbout(event.target.value)}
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
      </div>
      <TextArea
        label="Your message"
        data-testid="message"
        maxLength={MAX_MESSAGE}
        value={message}
        onChange={(event) => setMessage(event.target.value)}
        error={missing && message.trim() === "" ? "Write your message." : undefined}
        hint={`${formatCount(message.length)} of ${formatCount(MAX_MESSAGE)} characters`}
      />
      <Field
        label="Where we answer"
        data-testid="reply-to"
        type="email"
        autoComplete="email"
        value={address}
        onChange={(event) => setReplyTo(event.target.value)}
        error={missing && address.trim() === "" ? "Give an email address." : undefined}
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
