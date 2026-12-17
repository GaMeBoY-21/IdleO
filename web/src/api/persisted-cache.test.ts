import { QueryClient, QueryObserver } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

const stored = new Map<string, string>();
vi.mock("idb-keyval", () => ({
  get: async (key: string) => stored.get(key),
  set: async (key: string, value: string) => void stored.set(key, value),
  del: async (key: string) => void stored.delete(key),
}));

const { forget, restoreFor } = await import("./persisted-cache");

const settle = () => new Promise((resolve) => setTimeout(resolve, 1_100));

describe("the kept figures", () => {
  beforeEach(async () => {
    await forget();
    stored.clear();
  });

  it("brings back the same user's figures on their next visit, and only the home's", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    first.setQueryData(["wallet"], { availablePaise: 49_940 });
    first.setQueryData(["session", "x"], { id: "x" });
    await settle();

    // A new page: a fresh module and a fresh client, with only the browser's store carried over.
    vi.resetModules();
    const fresh = await import("./persisted-cache");
    const next = new QueryClient();
    await fresh.restoreFor(next, "asha");
    expect(next.getQueryData(["wallet"])).toEqual({ availablePaise: 49_940 });
    expect(next.getQueryData(["session", "x"])).toBeUndefined();
    await fresh.forget();
  });

  it("keeps of the account only what the first paint draws, under a key of its own", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    first.setQueryData(["me"], {
      id: "0190a1b2-0000-7000-8000-000000000001",
      displayName: null,
      email: "asha@mail.example",
      emailUndeliverable: false,
      createdAt: "2026-10-01T00:00:00Z",
      signInMethods: ["google"],
      status: "active",
      username: "asha_k",
      unreadNotifications: 2,
      notices: {
        accepted: true,
        ageConfirmed: true,
        minimumAge: 18,
        privacyVersion: "p1",
        termsVersion: "t1",
      },
    });
    await settle();

    const written = [...stored.values()].join();
    for (const held of [
      "mail.example",
      "signInMethods",
      "createdAt",
      "0190a1b2",
      "termsVersion",
      "minimumAge",
      "asha_k",
    ]) {
      expect(written, `${held} isn't kept in the browser`).not.toContain(held);
    }

    vi.resetModules();
    const fresh = await import("./persisted-cache");
    const next = new QueryClient();
    await fresh.restoreFor(next, "asha");
    expect(next.getQueryData(["me"]), "no screen reads a partial account as the whole one").toBeUndefined();
    expect(next.getQueryData(["kept-me"])).toEqual({
      displayName: null,
      emailName: "asha",
      status: "active",
      accepted: true,
      named: true,
      unreadNotifications: 2,
    });

    // Saved again with nothing newer fetched, it stays; a newer account replaces it.
    next.setQueryData(["wallet"], { availablePaise: 1 });
    await settle();
    expect([...stored.values()].join()).toContain("emailName");
    next.setQueryData(["me"], {
      displayName: "Asha K",
      email: "asha@mail.example",
      status: "active",
      unreadNotifications: 0,
      notices: { accepted: true },
    });
    await settle();
    const saved = [...stored.values()].join();
    expect(saved).toContain("Asha K");
    expect(saved).not.toContain("mail.example");
    await fresh.forget();
  });

  it("never keeps what hangs off the account, nor takes it for the account", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    // Account's decisions, read before the account itself: the first query whose key starts with "me".
    first.setQueryData(["me", "enforcements"], {
      enforcements: [{ id: "e1", title: "Suspended for misconduct", reason: "held-for-review" }],
    });
    first.setQueryData(["me"], {
      displayName: null,
      email: "asha@mail.example",
      status: "active",
      unreadNotifications: 0,
      notices: { accepted: true },
    });
    first.setQueryData(["wallet"], { availablePaise: 7 });
    await settle();

    const written = [...stored.values()].join();
    expect(written, "the decisions about the account").not.toContain("held-for-review");
    expect(written, "the whole account").not.toContain("mail.example");
    expect(written).toContain("emailName");
    await forget();
  });

  it("brings back an owner's laptops, a laptop and their earnings, but nothing that hangs off a laptop", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    first.setQueryData(["hosts"], { hosts: [] });
    first.setQueryData(["host", "h1"], { id: "h1" });
    first.setQueryData(["earnings"], { pages: [], pageParams: [] });
    first.setQueryData(["host", "h1", "telemetry"], { now: null });
    first.setQueryData(["host", "h1", "sessions"], { pages: [] });
    first.setQueryData(["host", "h1", "price-band"], { lowPaisePerMin: 1 });
    await settle();

    vi.resetModules();
    const fresh = await import("./persisted-cache");
    const next = new QueryClient();
    await fresh.restoreFor(next, "asha");
    expect(next.getQueryData(["hosts"])).toEqual({ hosts: [] });
    expect(next.getQueryData(["host", "h1"])).toEqual({ id: "h1" });
    expect(next.getQueryData(["earnings"])).toEqual({ pages: [], pageParams: [] });
    expect(next.getQueryData(["host", "h1", "telemetry"])).toBeUndefined();
    expect(next.getQueryData(["host", "h1", "sessions"])).toBeUndefined();
    expect(next.getQueryData(["host", "h1", "price-band"])).toBeUndefined();
    await fresh.forget();
  });

  it("refreshes restored figures once the screen has shown them, however recent", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    first.setQueryData(["sessions"], { sessions: [] });
    await settle();

    vi.resetModules();
    const fresh = await import("./persisted-cache");
    const next = new QueryClient({ defaultOptions: { queries: { staleTime: 30_000 } } });
    await fresh.restoreFor(next, "asha");
    const restored = next.getQueryCache().find({ queryKey: ["sessions"] });
    expect(restored?.state.data).toEqual({ sessions: [] });
    expect(restored?.isStale()).toBe(false);
    fresh.refreshRestored(next);
    expect(restored?.isStale()).toBe(true);
    await fresh.forget();
  });

  it("refreshes only what came from the restore, not what this page has fetched since", async () => {
    const first = new QueryClient();
    await restoreFor(first, "asha");
    first.setQueryData(["sessions"], { sessions: [] });
    await settle();

    vi.resetModules();
    const fresh = await import("./persisted-cache");
    const next = new QueryClient({ defaultOptions: { queries: { staleTime: 30_000 } } });
    await fresh.restoreFor(next, "asha");
    // The screen's own request, made after the restore and answered before the screen's first paint.
    let fetches = 0;
    const observer = new QueryObserver(next, {
      queryKey: ["hosts"],
      queryFn: () => {
        fetches++;
        return Promise.resolve({ hosts: [] });
      },
    });
    const stop = observer.subscribe(() => undefined);
    await vi.waitFor(() => expect(next.getQueryData(["hosts"])).toEqual({ hosts: [] }));

    fresh.refreshRestored(next);

    expect(fetches, "the screen's own request wasn't sent a second time").toBe(1);
    expect(
      next
        .getQueryCache()
        .find({ queryKey: ["sessions"] })
        ?.isStale(),
    ).toBe(true);
    expect(
      next
        .getQueryCache()
        .find({ queryKey: ["hosts"] })
        ?.isStale(),
    ).toBe(false);
    stop();
    await fresh.forget();
  });

  it("gives a different user nothing of the last one's", async () => {
    const asha = new QueryClient();
    await restoreFor(asha, "asha");
    asha.setQueryData(["wallet"], { availablePaise: 49_940 });
    await settle();
    expect(stored.size).toBe(1);

    const ravi = new QueryClient();
    await restoreFor(ravi, "ravi");
    expect(ravi.getQueryData(["wallet"])).toBeUndefined();
  });

  it("forgets everything on sign-out", async () => {
    const client = new QueryClient();
    await restoreFor(client, "asha");
    client.setQueryData(["wallet"], { availablePaise: 1 });
    await settle();
    expect(stored.size).toBe(1);
    await forget();
    expect(stored.size).toBe(0);
  });

  it("names who they were kept for, and no one when there are none or they're over a day old", async () => {
    const kept = (timestamp: number) =>
      JSON.stringify({ buster: "asha", timestamp, clientState: { mutations: [], queries: [] } });
    const page = async () => {
      vi.resetModules();
      return (await import("./persisted-cache")).keptUser();
    };
    expect(await page()).toBeNull();
    stored.set("idleo.home-cache", kept(Date.now() - 60_000));
    expect(await page()).toBe("asha");
    stored.set("idleo.home-cache", kept(Date.now() - 25 * 60 * 60_000));
    expect(await page()).toBeNull();
  });

  it("takes one person's figures off the screen when sign-in names someone else", async () => {
    const client = new QueryClient();
    await restoreFor(client, "asha");
    client.setQueryData(["wallet"], { availablePaise: 500 });
    await restoreFor(client, "ravi");
    expect(client.getQueryData(["wallet"])).toBeUndefined();
  });
});
