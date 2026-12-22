import type { ThreadMessage } from "@/api/messages";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { Sheet, SheetClose } from "@/components/ui/Sheet";
import { canDeleteForEveryone } from "./rules";

/**
 * Deleting a message (ADR 0082): from the person's own side only, or, their own within an hour, for both. What's deleted
 * for both is still kept for a while for a report to show, and it says so before they choose.
 */
export function DeleteMessage({
  line,
  now,
  busy,
  error,
  onRemove,
  onClose,
}: {
  line: ThreadMessage;
  now: number;
  busy: boolean;
  error: string | null;
  onRemove: (everyone: boolean) => void;
  onClose: () => void;
}) {
  const both = canDeleteForEveryone(line, now);
  return (
    <Sheet
      open
      onOpenChange={(open) => !open && onClose()}
      title="Delete this message?"
      description={
        <p className="text-small text-ink-subtle">
          {both
            ? "Delete for both leaves “Message deleted” in its place. Its words are kept for 30 days, for a report only."
            : "It goes from your side of the conversation. They still see it."}
        </p>
      }
    >
      {error && <Banner tone="danger">{error}</Banner>}
      <div className="flex flex-col-reverse gap-2 md:flex-row md:justify-end">
        <SheetClose asChild>
          <Button variant="ghost" large data-testid="keep">
            Keep it
          </Button>
        </SheetClose>
        <Button
          variant={both ? "secondary" : "danger"}
          large
          disabled={busy}
          data-testid="delete-mine"
          onClick={() => onRemove(false)}
        >
          Delete for me
        </Button>
        {both && (
          <Button
            variant="danger"
            solid
            large
            busy={busy}
            data-testid="delete-both"
            onClick={() => onRemove(true)}
          >
            Delete for both
          </Button>
        )}
      </div>
    </Sheet>
  );
}
