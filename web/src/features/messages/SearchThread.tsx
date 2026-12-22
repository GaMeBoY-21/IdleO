import { X } from "lucide-react";
import { useEffect, useId, useRef, useState } from "react";
import { useSearchThread, type ThreadMessage } from "@/api/messages";
import { Button } from "@/components/ui/Button";
import { Moment } from "@/components/ui/Time";
import { problemMessage } from "@/lib/problems";

/**
 * Looking for words in one conversation (ADR 0082), newest first. The words are sealed where they're kept, so the
 * server reads the conversation back a stretch at a time: "Search older messages" reads the next one.
 */
export function SearchThread({
  threadId,
  other,
  onPick,
  onClose,
}: {
  threadId: string;
  other: string;
  onPick: (messageId: string) => void;
  onClose: () => void;
}) {
  const id = useId();
  const search = useSearchThread(threadId);
  const [typed, setTyped] = useState("");
  const [asked, setAsked] = useState("");
  const [found, setFound] = useState<{ matches: ThreadMessage[]; next: string | null } | null>(null);
  const box = useRef<HTMLInputElement>(null);
  useEffect(() => box.current?.focus(), []);

  const run = (q: string, before?: string) => {
    search.mutate(
      { q, before },
      {
        onSuccess: (answer) =>
          setFound((now) => ({
            matches: [...(before ? (now?.matches ?? []) : []), ...answer.matches],
            next: answer.nextCursor ?? null,
          })),
      },
    );
  };

  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <form
        role="search"
        className="flex items-center gap-2 border-b border-hairline px-4 py-2"
        onSubmit={(event) => {
          event.preventDefault();
          const q = typed.trim();
          if (q) {
            setAsked(q);
            setFound(null);
            run(q);
          }
        }}
      >
        <label htmlFor={id} className="sr-only">
          Search this conversation
        </label>
        <input
          ref={box}
          id={id}
          type="search"
          value={typed}
          maxLength={100}
          data-testid="search-box"
          onChange={(event) => setTyped(event.target.value)}
          onKeyDown={(event) => event.key === "Escape" && onClose()}
          className="min-h-control min-w-0 flex-1 rounded-control border border-control bg-canvas px-4 text-body text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ink pointer-coarse:min-h-touch"
        />
        <Button type="submit" variant="secondary" busy={search.isPending} disabled={!typed.trim()}>
          Search
        </Button>
        <button
          type="button"
          aria-label="Close the search"
          onClick={onClose}
          className="flex size-control shrink-0 items-center justify-center rounded-control text-ink-subtle hover:bg-surface-2 hover:text-ink pointer-coarse:size-touch"
        >
          <X aria-hidden="true" className="size-4" strokeWidth={2} />
        </button>
      </form>
      <div className="flex min-h-0 flex-1 flex-col overflow-y-auto px-4 py-2" aria-live="polite">
        {search.isError && <p className="py-2 text-small text-danger">{problemMessage(search.error)}</p>}
        {found && found.matches.length === 0 && !search.isPending && (
          <p className="py-2 text-small text-ink-subtle">
            {found.next ? (
              "Nothing in the newest messages."
            ) : (
              <>
                Nothing says “<span translate="no">{asked}</span>”.
              </>
            )}
          </p>
        )}
        {found && found.matches.length > 0 && (
          <ol className="flex flex-col divide-y divide-hairline">
            {found.matches.map((match) => (
              <li key={match.id}>
                <button
                  type="button"
                  data-testid="search-result"
                  onClick={() => onPick(match.id)}
                  className="flex w-full flex-col gap-1 rounded-control px-2 py-2 text-start hover:bg-surface-2"
                >
                  <span className="text-caption text-ink-subtle">
                    {match.mine ? "You" : <span translate="no">{other}</span>} ·{" "}
                    <Moment value={match.createdAt} />
                  </span>
                  <span translate="no" className="line-clamp-3 text-small break-words">
                    {match.body}
                  </span>
                </button>
              </li>
            ))}
          </ol>
        )}
        {found?.next && (
          <div className="flex justify-center py-2">
            <Button
              variant="ghost"
              busy={search.isPending}
              onClick={() => run(asked, found.next ?? undefined)}
            >
              Search older messages
            </Button>
          </div>
        )}
      </div>
    </div>
  );
}
