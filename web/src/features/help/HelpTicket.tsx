import { useState } from "react";
import { SectionHeader } from "@/components/ui/Headers";
import { useSearch } from "wouter";
import { api, data } from "@/api/client";
import { useContact, useReplyTicket, useTicket } from "@/api/support";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Button } from "@/components/ui/Button";
import { TextArea } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { problemMessage } from "@/lib/problems";
import { MAX_MESSAGE, ticketNumber, ticketStatus } from "@/lib/support";
import { formatDateTime, formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { Attach, type Attached } from "./Attach";

/**
 * One of the person's messages to us and our answers (ADR 0037), with a reply box: "Reply here, not by email", since
 * our address takes no replies. Someone else's is not found.
 */
export function HelpTicket() {
  const id = new URLSearchParams(useSearch()).get("id") ?? "";
  const thread = useTicket(id);
  const contact = useContact();
  const reply = useReplyTicket(id);
  const [message, setMessage] = useState("");
  const [missing, setMissing] = useState(false);
  const [attached, setAttached] = useState<Attached[]>([]);
  const [unopened, setUnopened] = useState(false);
  // A file is only ever downloaded, by a link that lasts a few minutes (ADR 0106).
  const download = async (attachment: string) => {
    setUnopened(false);
    try {
      const link = await data(
        api.GET("/v1/support/tickets/{id}/attachments/{attachment}", {
          params: { path: { id, attachment } },
        }),
      );
      location.assign(link.url);
    } catch {
      setUnopened(true);
    }
  };
  const ticket = thread.data?.ticket;
  useTitle(ticket ? `Message ${ticketNumber(ticket.number)}` : "Message");
  const since = staleSince(thread);
  const topic = ticket
    ? (contact.data?.topics.find((candidate) => candidate.code === ticket.topic)?.label ?? ticket.topic)
    : null;

  return (
    <AccountFrame
      trail={[
        { label: "Account", href: "/account/" },
        { label: "Help", href: "/account/help/" },
      ]}
      title={ticket ? `Message ${ticketNumber(ticket.number)}` : "Message"}
    >
      {since !== null && <StaleNotice updatedAt={since} />}
      <section aria-labelledby="thread-title" className="flex w-full max-w-form flex-col gap-4">
        <SectionHeader id="thread-title">{ticket?.subject ?? topic ?? " "}</SectionHeader>
        {thread.data && ticket ? (
          <>
            <p className="text-small text-ink-subtle">
              {ticketStatus(ticket)} · sent {formatDay(ticket.createdAt)}
              {ticket.dueAt ? ` · we answer by ${formatDay(ticket.dueAt)}` : ""}
            </p>
            <ol className="flex flex-col gap-2">
              {thread.data.messages.map((entry) => (
                <li
                  key={`${entry.createdAt}${entry.author}`}
                  className={`flex flex-col gap-1 rounded-control p-4 ${entry.author === "admin" ? "bg-canvas" : "border border-hairline bg-surface-1 "}`}
                >
                  <p className="text-caption text-ink-subtle">
                    {entry.author === "admin" ? "We wrote" : "You wrote"}, {formatDateTime(entry.createdAt)}
                  </p>
                  <p className="whitespace-pre-wrap break-words text-body">{entry.body}</p>
                  {entry.attachments.map((file) => (
                    <button
                      key={file.id}
                      type="button"
                      className="self-start break-all text-small underline"
                      onClick={() => void download(file.id)}
                    >
                      Download {file.name}
                    </button>
                  ))}
                </li>
              ))}
            </ol>
            {unopened && (
              <p role="alert" className="text-small text-danger">
                We couldn't fetch that file. Try again.
              </p>
            )}
            <form
              noValidate
              className="flex flex-col gap-2"
              onSubmit={(event) => {
                event.preventDefault();
                setMissing(message.trim() === "");
                if (message.trim() !== "") {
                  reply.mutate(
                    { message: message.trim(), attachments: attached.map((file) => file.id) },
                    {
                      onSuccess: () => {
                        setMessage("");
                        setAttached([]);
                      },
                    },
                  );
                }
              }}
            >
              <TextArea
                label="Reply here, not by email"
                data-testid="reply"
                maxLength={MAX_MESSAGE}
                value={message}
                onChange={(event) => setMessage(event.target.value)}
                error={
                  missing && message.trim() === ""
                    ? "Write your reply."
                    : reply.isError
                      ? problemMessage(reply.error)
                      : undefined
                }
                hint="Our email address takes no replies. We email you when we answer."
              />
              <Attach attached={attached} onChange={setAttached} />
              <Button type="submit" data-testid="send-reply" busy={reply.isPending} className="self-end">
                Send reply
              </Button>
            </form>
          </>
        ) : thread.isError ? (
          <ErrorState
            error={thread.error}
            what="this message"
            onRetry={() => void thread.refetch()}
            retrying={thread.isFetching}
          />
        ) : (
          <div className="flex flex-col gap-2" role="status" aria-label="Loading this message">
            <SkeletonLine size="small" width="w-1/2" />
            <SkeletonLine size="body" width="w-full" />
            <SkeletonLine size="body" width="w-5/6" />
          </div>
        )}
      </section>
    </AccountFrame>
  );
}
