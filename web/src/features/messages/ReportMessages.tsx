import { useRef, useState } from "react";
import { useReportMessages, type ReportReason } from "@/api/messages";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { TextArea } from "@/components/ui/Inputs";
import { Option } from "@/components/ui/Option";
import { Sheet, SheetClose } from "@/components/ui/Sheet";
import { ApiError } from "@/api/errors";
import { problemMessage } from "@/lib/problems";

/** The reasons, in the server's order and with its values (ADR 0078). */
export const MESSAGE_REPORT_REASONS: readonly { value: ReportReason; title: string; detail: string }[] = [
  {
    value: "pay_outside",
    title: "Asking to pay or talk outside IdleO",
    detail: "A number, an email, UPI or another app",
  },
  { value: "abuse", title: "Abuse", detail: "Threats, insults or harassment" },
  { value: "spam", title: "Spam", detail: "Ads or the same message again and again" },
  {
    value: "unsafe_or_illegal",
    title: "Unsafe or illegal",
    detail: "Something that could hurt someone or break the law",
  },
  { value: "other", title: "Something else", detail: "Anything we haven't listed" },
];

const DETAILS_MAX = 1000;

/**
 * Report a conversation, or one of their messages (ADR 0078): the reason, what happened, and Send. Trust & Safety reads
 * the conversation within a day; it's the only way anyone at IdleO reads it. The Idempotency-Key belongs to the form as
 * it stands, so sending again after a lost answer makes no second report.
 */
export function ReportMessages({
  threadId,
  messageId,
  other,
  open,
  onOpenChange,
}: {
  threadId: string;
  messageId: string | undefined;
  other: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const report = useReportMessages(threadId);
  const [reason, setReason] = useState<ReportReason | null>(null);
  const [details, setDetails] = useState("");
  const attempt = useRef<{ body: string; key: string } | null>(null);
  const alreadyOpen =
    report.error instanceof ApiError && report.error.type === "/problems/report-already-open";
  const sent = report.isSuccess || alreadyOpen;

  const send = () => {
    if (reason === null) {
      return;
    }
    const body = JSON.stringify({ reason, messageId, details: details.trim() });
    if (attempt.current?.body !== body) {
      attempt.current = { body, key: crypto.randomUUID() };
    }
    report.mutate({ reason, messageId, details: details.trim() || undefined, key: attempt.current.key });
  };

  return (
    <Sheet
      open={open}
      onOpenChange={onOpenChange}
      title={sent ? "Report sent" : messageId ? "Report this message" : `Report ${other}`}
      description={
        <p className="text-small text-ink-subtle">
          {alreadyOpen
            ? "You've already reported this conversation, and we're looking at it."
            : sent
              ? "Trust & Safety will look at it within a day. You can block them from ⋯ meanwhile."
              : "Trust & Safety reads a conversation only when it's reported, and acts within a day."}
        </p>
      }
    >
      {sent ? (
        <SheetClose asChild>
          <Button variant="primary" large>
            Done
          </Button>
        </SheetClose>
      ) : (
        <form
          className="flex flex-col gap-4"
          onSubmit={(event) => {
            event.preventDefault();
            send();
          }}
        >
          <div role="group" aria-label="What's wrong" className="flex flex-col gap-1">
            {MESSAGE_REPORT_REASONS.map((option) => (
              <Option
                key={option.value}
                title={option.title}
                detail={option.detail}
                selected={reason === option.value}
                onClick={() => setReason(option.value)}
              />
            ))}
          </div>
          <TextArea
            label="Tell us more (optional)"
            value={details}
            rows={3}
            maxLength={DETAILS_MAX}
            onChange={(event) => setDetails(event.target.value)}
          />
          {report.isError && <Banner tone="danger">{problemMessage(report.error)}</Banner>}
          <div className="flex flex-col-reverse gap-2 md:flex-row md:justify-end">
            <SheetClose asChild>
              <Button variant="ghost" large>
                Cancel
              </Button>
            </SheetClose>
            <Button type="submit" variant="primary" large busy={report.isPending} disabled={reason === null}>
              Send report
            </Button>
          </div>
        </form>
      )}
    </Sheet>
  );
}
