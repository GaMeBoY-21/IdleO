import {
  MutationCache,
  QueryCache,
  QueryClient,
  skipToken,
  useInfiniteQuery,
  useQuery,
  useQueryClient,
  type InfiniteData,
} from "@tanstack/react-query";
import { useAfterPaint } from "@/lib/after-first-screen";
import { readIn } from "@/words/reader";
import { api, data } from "./client";
import { ApiError } from "./errors";
import { sendToEmailSignIn, sendToInviteStep } from "./invite-required";
import { authStore } from "@/auth";
import { isPauseRefusal, STATUS_KEY } from "./status";
import { KEPT_ME_KEY, keptMe, type KeptMe } from "./kept-me";
import type { components } from "./schema.gen";

export type Session = components["schemas"]["SessionResponse"];
type Me = components["schemas"]["MeResponse"];
export type Wallet = components["schemas"]["WalletResponse"];
export type HistoryEntry = components["schemas"]["HistoryEntry"];
export type Output = components["schemas"]["Output"];
export type SessionList = components["schemas"]["SessionList"];
export type Template = components["schemas"]["TemplateResponse"];
export type UploadInfo = components["schemas"]["UploadResponse"];

/**
 * The cache rules (ADR 0018), in one place:
 * - Everything is fresh for 30 s, then refetched when a screen mounts or the window regains focus.
 * - While any session in view can still change, the session lists and the wallet poll every 5 s; once every one
 *   is settled, polling stops. Polling pauses while the tab is hidden.
 * - An open session follows its event stream (src/api/useSessionStream.ts), which writes each snapshot here
 *   (writeSession); it polls every 5 s only while the stream is down.
 * - A 4xx is never retried (it won't change); anything else is retried twice, with backoff.
 * - Money is only ever what the server last returned: nothing is updated optimistically.
 */
export function createQueryClient(): QueryClient {
  // An account the server says has no invite code yet is waiting, whatever was cached about it; the invite step
  // then stays, rather than sending it back to where it came from.
  const onError = (error: unknown) => {
    // Only the renter app has phone sign-in (ADR 0068), so only it can be asked for the email.
    if ((import.meta.env.IDLEO_WEB_SITE ?? "app") !== "admin") {
      sendToEmailSignIn(error, () => authStore.signOut("signed-out"));
    }
    if (sendToInviteStep(error) === "/invite/") {
      client.setQueryData<Me>(keys.me, (me) => (me ? { ...me, status: "waiting" } : me));
    }
    // A part of IdleO is paused, or it's in maintenance (ADR 0056): the frame's banner says so now.
    if (isPauseRefusal(error)) {
      void client.invalidateQueries({ queryKey: STATUS_KEY });
    }
  };
  const client: QueryClient = new QueryClient({
    queryCache: new QueryCache({ onError }),
    mutationCache: new MutationCache({ onError }),
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        gcTime: 5 * 60_000,
        refetchOnWindowFocus: true,
        refetchIntervalInBackground: false,
        retry: (failures, error) =>
          !(error instanceof ApiError && error.status >= 400 && error.status < 500) && failures < 2,
      },
    },
  });
  // Wherever the account comes from, the server or the last visit, what it says about its region is how everything is written.
  client.getQueryCache().subscribe(({ query }) => {
    const of = (query.queryKey as readonly unknown[])[0];
    if (of === keys.me[0] || of === KEPT_ME_KEY[0]) {
      const known = (query.state.data as { region?: KeptMe["region"] } | undefined)?.region;
      if (known) {
        readIn(known);
      }
    }
  });
  // A log can hold 150,000 lines: comparing each new copy with the last, as the cache does by default, would cost
  // more than drawing it. Its lines are only ever added to, so the new copy is taken as it is.
  client.setQueryDefaults(["logs"], { structuralSharing: false });
  return client;
}

export const LIVE_STATES = new Set([
  "REQUESTED",
  "MATCHED",
  "PROVISIONING",
  "RUNNING",
  "HOST_LOST",
  "FINISHING",
]);
export const isLive = (session: Pick<Session, "state">) => LIVE_STATES.has(session.state);

/**
 * Whether a session's figures can still change: until the API says it's settled (ended, its last settlement
 * posted and its hold released), it's watched.
 */
export const isChanging = (session: Pick<Session, "settled">) => !session.settled;

export const SESSIONS_POLL_MS = 5_000;
/** How often an open session is read while its stream is down. */
export const SESSION_POLL_MS = 5_000;

export const keys = {
  me: ["me"] as const,
  wallet: ["wallet"] as const,
  /** Home's list, the newest page; every list of sessions starts with this key. */
  sessions: ["sessions"] as const,
  sessionsList: (active: boolean) => ["sessions", "list", active] as const,
  session: (id: string) => ["session", id] as const,
  logs: (id: string) => ["logs", id] as const,
  outputs: (id: string) => ["outputs", id] as const,
  history: ["history"] as const,
  availability: ["availability"] as const,
  /** My files, every page; an upload's own entry is ["upload", id]. */
  uploads: ["uploads"] as const,
};

type CachedList = SessionList | InfiniteData<SessionList>;

const pagesOf = (list: CachedList): SessionList[] => ("pages" in list ? list.pages : [list]);

/**
 * The one way a session's newer state enters the cache: its own entry, and its row in every list that holds it,
 * so the session screen, Home and All sessions show the same figures. Nothing else keeps session state.
 */
export function writeSession(client: QueryClient, session: Session): void {
  client.setQueryData(keys.session(session.id), session);
  client.setQueriesData<CachedList>({ queryKey: keys.sessions }, (list) => {
    if (!list || !pagesOf(list).some((page) => page.sessions.some((s) => s.id === session.id))) {
      return list;
    }
    const replace = (page: SessionList): SessionList => ({
      ...page,
      sessions: page.sessions.map((s) => (s.id === session.id ? session : s)),
    });
    return "pages" in list ? { ...list, pages: list.pages.map(replace) } : replace(list);
  });
}

/** A session as a list last showed it, so opening it from a list shows it at once (web/DESIGN.md principle 5). */
function fromLists(client: QueryClient, id: string): { session: Session; at: number } | undefined {
  for (const query of client.getQueryCache().findAll({ queryKey: keys.sessions })) {
    const list = query.state.data as CachedList | undefined;
    const session =
      list &&
      pagesOf(list)
        .flatMap((page) => page.sessions)
        .find((s) => s.id === id);
    if (session) {
      return { session, at: query.state.dataUpdatedAt };
    }
  }
  return undefined;
}

const meQuery = () => ({ queryKey: keys.me, queryFn: () => data(api.GET("/v1/me")), staleTime: 5 * 60_000 });

export function useMe() {
  return useQuery(meQuery());
}

/** The account, asked for only once the screen has painted: for what can wait, like the Terms step's check. */
export function useMeAfterPaint() {
  return useQuery({ ...meQuery(), enabled: useAfterPaint() });
}

/** What the frame draws of the account, as far as it's already known (fetched by a screen, or kept): it never asks for it. */
export function useCachedMe(): KeptMe | undefined {
  const me = useQuery({ ...meQuery(), enabled: false });
  // Only ever written from the browser's store (persisted-cache.ts), never fetched: skipToken says so, so a refetch of
  // every query (after a download, a sign-in) passes it by instead of complaining it has nothing to fetch with.
  const kept = useQuery<KeptMe>({ queryKey: KEPT_ME_KEY, queryFn: skipToken });
  return me.data ? keptMe(me.data) : kept.data;
}

export function useSessions(enabled = true) {
  return useQuery({
    queryKey: keys.sessions,
    enabled,
    queryFn: () => data(api.GET("/v1/sessions")),
    refetchInterval: (query) => (query.state.data?.sessions.some(isChanging) ? SESSIONS_POLL_MS : false),
  });
}

export const SESSIONS_PAGE = 20;

/** All sessions, active or ended, newest first, a page at a time; polled while any in view can still change. */
export function useSessionPages(active: boolean) {
  return useInfiniteQuery({
    queryKey: keys.sessionsList(active),
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/sessions", {
          params: { query: { active, limit: SESSIONS_PAGE, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
    refetchInterval: (query) =>
      query.state.data?.pages.some((page) => page.sessions.some(isChanging)) ? SESSIONS_POLL_MS : false,
  });
}

/**
 * The wallet; `live` while a session's figures can change (isChanging), since holds and charges then change.
 * `enabled` false holds the first fetch back (useAfterPaint), showing what's cached meanwhile.
 */
export function useWallet(live = false, enabled = true) {
  return useQuery({
    queryKey: keys.wallet,
    enabled,
    queryFn: () => data(api.GET("/v1/wallet")),
    refetchInterval: live ? SESSIONS_POLL_MS : false,
  });
}

/** One session; `poll` while its event stream is down, so its figures keep moving. */
export function useSession(id: string | null, poll = false) {
  const client = useQueryClient();
  return useQuery({
    queryKey: keys.session(id ?? ""),
    enabled: id !== null,
    queryFn: () => data(api.GET("/v1/sessions/{id}", { params: { path: { id: id! } } })),
    initialData: () => (id === null ? undefined : fromLists(client, id)?.session),
    initialDataUpdatedAt: () => (id === null ? undefined : fromLists(client, id)?.at),
    refetchInterval: (query) =>
      poll && query.state.data && isChanging(query.state.data) ? SESSION_POLL_MS : false,
  });
}

/** A completed session's outputs; their links last 15 minutes, so they're refetched before that. */
export function useOutputs(id: string, completed: boolean) {
  return useQuery({
    queryKey: keys.outputs(id),
    enabled: completed,
    queryFn: () => data(api.GET("/v1/sessions/{id}/outputs", { params: { path: { id } } })),
    staleTime: 10 * 60_000,
    refetchInterval: 10 * 60_000,
  });
}

export const HISTORY_PAGE = 20;

export function useHistory(enabled = true) {
  return useInfiniteQuery({
    queryKey: keys.history,
    enabled,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/wallet/transactions", {
          params: { query: { limit: HISTORY_PAGE, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
  });
}

/**
 * An upload's name, size and status: Book's earlier upload, and a session's data. `enabled` false holds the fetch
 * back (useAfterPaint). An upload that's gone is a 404, which isn't retried.
 */
export function useUploadInfo(id: string | null, enabled = true) {
  return useQuery({ ...uploadInfo(id ?? ""), enabled: id !== null && enabled });
}

/** One upload's query, for a screen that reads several (useQueries). */
export const uploadInfo = (id: string) => ({
  queryKey: ["upload", id],
  queryFn: () => data(api.GET("/v1/uploads/{id}", { params: { path: { id } } })),
});

export const UPLOADS_PAGE = 20;

/** My files (ADR 0022): the renter's uploads, newest first, a page at a time. */
export function useUploadPages(enabled = true) {
  return useInfiniteQuery({
    queryKey: keys.uploads,
    enabled,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) =>
      data(
        api.GET("/v1/uploads", {
          params: { query: { limit: UPLOADS_PAGE, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    getNextPageParam: (last) => last.nextCursor ?? null,
  });
}

/** What's free now, by GPU (ADR 0019): counts and prices, never a host. */
export function useAvailability(enabled = true, liveEvery?: number) {
  return useQuery({
    queryKey: keys.availability,
    enabled,
    queryFn: () => data(api.GET("/v1/availability")),
    // Read again on a timer only while the tab is visible (react-query pauses an interval in the background).
    refetchInterval: liveEvery ?? false,
  });
}

export function useTemplates() {
  return useQuery({
    queryKey: ["templates"],
    queryFn: () => data(api.GET("/v1/templates")),
    staleTime: 60 * 60_000,
  });
}

/**
 * Whether template names are known (or can't be, after an error). Names wrap rather than being cut off, so a
 * screen that shows them waits for them, or a name arriving would change a row's height.
 */
export function useTemplatesKnown(): boolean {
  const templates = useTemplates();
  return templates.data !== undefined || templates.isError;
}

/** A template's name by id, or the id itself until the list arrives. */
export function useTemplateName(): (id: string) => string {
  const templates = useTemplates();
  return (id) => templates.data?.templates.find((template) => template.id === id)?.name ?? id;
}
