import { ApiError } from "./errors";
import type { ArrivedMessage, MessagesStream } from "./messages";
import { backoff, readEvents } from "./stream";

export interface MessagesFollowerDeps {
  /** Opens `GET /v1/messages/events` with a fresh token. */
  open: (signal: AbortSignal) => Promise<Response>;
  /**
   * The unread count and what this app hasn't said it has, on connect and whenever the person's conversations change.
   */
  onMessages: (unread: number, arrived: ArrivedMessage[]) => void;
  /** Who is typing to them now. */
  onTyping: (threads: { threadId: string; forMillis: number }[]) => void;
  onStatus: (status: MessagesStream) => void;
  sleep?: (ms: number, signal: AbortSignal) => Promise<void>;
  random?: () => number;
}

const wait = (ms: number, signal: AbortSignal) =>
  new Promise<void>((resolve) => {
    const timer = setTimeout(resolve, ms);
    signal.addEventListener(
      "abort",
      () => {
        clearTimeout(timer);
        resolve();
      },
      { once: true },
    );
  });

/**
 * Follows the person's messages for as long as the app is open (ADR 0078): each `messages` event hands over the unread
 * count and what has arrived, each `typing` event who is typing. The server closes the stream after 10 minutes, and it reopens at once with a fresh token; a dropped one is
 * retried after 1 to 30 seconds of backoff, and says `down` once a retry has failed too. A refusal (the account can't
 * have messages yet, 403; too many tabs, 429) isn't retried in a loop: it waits the longest backoff.
 */
export async function followMessages(deps: MessagesFollowerDeps, signal: AbortSignal): Promise<void> {
  const sleep = deps.sleep ?? wait;
  const random = deps.random ?? Math.random;
  let failures = 0;
  // Read through a function: the loop's own test would otherwise convince the checker it can't have changed.
  const stopped = () => signal.aborted;
  deps.onStatus("connecting");
  while (!signal.aborted) {
    try {
      const response = await deps.open(signal);
      if (!response.ok) {
        throw ApiError.of(response.status, await response.json().catch(() => null));
      }
      const stream = { heard: false };
      await readEvents(response, (event) => {
        if (event.event === "typing") {
          deps.onTyping(
            (JSON.parse(event.data) as { threads: { threadId: string; forMillis: number }[] }).threads,
          );
        }
        if (event.event !== "messages") {
          return;
        }
        const said = JSON.parse(event.data) as { unread: number; arrived?: ArrivedMessage[] };
        deps.onMessages(said.unread, said.arrived ?? []);
        if (!stream.heard) {
          stream.heard = true;
          failures = 0;
          deps.onStatus("live");
        }
      });
      if (!stream.heard) {
        throw new Error("the stream closed before its first event");
      }
    } catch (error) {
      if (stopped()) {
        return;
      }
      failures++;
      if (failures > 1) {
        deps.onStatus("down");
      }
      const refused = error instanceof ApiError && error.status < 500 && error.status !== 408;
      await sleep(refused ? backoff(6, random) : backoff(failures, random), signal);
    }
  }
}
