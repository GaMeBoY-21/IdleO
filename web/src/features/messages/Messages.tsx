import { useEffect } from "react";
import { useLocation, useSearch } from "wouter";
import { threadsOf, useSessionThread, useThreads } from "@/api/messages";
import { PageTitle } from "@/components/ui/Headers";
import { FIT_FRAME } from "@/components/shell/Layout";
import { useWide } from "@/lib/media";
import { useTitle } from "@/lib/title";
import { cn } from "@/lib/cn";
import { Conversation, NoConversation } from "./Conversation";
import { ThreadList } from "./ThreadList";

/** The screen's address for a conversation, and the session a first message would be about. */
export const threadHref = (threadId: string, sessionId?: string | null) =>
  `/messages/?thread=${threadId}${sessionId ? `&session=${sessionId}` : ""}`;

/**
 * Messages (ADR 0078), on the renter app and the host site alike: the conversations on the start side, the open one
 * beside them, its composer at the foot. On a phone and a narrow window, the list or the conversation, one at a time.
 * Reached from the nav, from an email (`?thread=`), and from a session's "Message the host" (`?session=`), which finds
 * the session's conversation and opens it with the session attached to what's written next.
 */
export function Messages() {
  useTitle("Messages");
  const search = new URLSearchParams(useSearch());
  const threadId = search.get("thread");
  const sessionId = search.get("session");
  const [, navigate] = useLocation();
  const forSession = useSessionThread(threadId === null ? sessionId : null);

  useEffect(() => {
    if (forSession.data) {
      navigate(threadHref(forSession.data.id, sessionId), { replace: true });
    }
  }, [forSession.data, navigate, sessionId]);

  const open = threadId !== null;
  const threads = useThreads();
  const empty = threads.isSuccess && threadsOf(threads.data).length === 0;
  // Everything archived is not the same as never having written: the list stays, with the way to the archive.
  const archived = useThreads(true, empty);
  const none = empty && archived.isSuccess && threadsOf(archived.data).length === 0;
  // From a tablet the top bar names the screen; on a laptop the two panes fill the window under it.
  const laptop = useWide();
  // One error, in the list's place, not an error beside "Choose a conversation".
  const failed = threads.isError && !threads.data && !open;
  return (
    <div className={cn(FIT_FRAME, "flex min-h-0 flex-1 flex-col", open && "max-md:pb-0")}>
      <PageTitle hidden={open || laptop} tabTitle="Messages" className="mb-4">
        Messages
      </PageTitle>
      <div className="grid min-h-0 flex-1 grid-cols-1 gap-4 xl:gap-0 xl:fit-screen-h xl:flex-none xl:cols-rail-lg xl:grid-rows-1">
        {/* With no conversations at all, a laptop shows one calm panel across the screen, not an empty list beside it. */}
        <div className={cn("min-h-0 flex-col", open ? "hidden xl:flex" : none ? "flex xl:hidden" : "flex")}>
          <ThreadList current={threadId} />
        </div>
        <div
          className={cn(
            "min-h-0 flex-col",
            // An open conversation is the height of the window, so the box to write in is always in reach.
            open ? "flex max-md:chat-h md:max-xl:fit-screen-h" : "hidden xl:flex",
            none && !open && "xl:col-span-full",
          )}
        >
          {failed ? (
            // The list says what went wrong; the frame stays whole beside it.
            <div className="flex-1 rounded-e-card border border-hairline bg-surface-1" />
          ) : open ? (
            <Conversation key={threadId} threadId={threadId} sessionId={sessionId} />
          ) : (
            <NoConversation
              none={none}
              missing={sessionId !== null && forSession.isError}
              finding={sessionId !== null && forSession.isLoading}
            />
          )}
        </div>
      </div>
    </div>
  );
}
