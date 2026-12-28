import "fake-indexeddb/auto";
import { beforeEach, describe, expect, it, vi } from "vitest";

/** Firebase's auth as a page starts: nobody until the saved sign-in has been read from IndexedDB. */
const auth = vi.hoisted(() => {
  const state = {
    changed: null as ((user: null) => void) | null,
    currentUser: null as { getIdToken: (force?: boolean) => Promise<string> } | null,
    ready: Promise.resolve(),
    authStateReady: () => state.ready,
  };
  return state;
});

vi.mock("firebase/app", () => ({ initializeApp: () => ({}) }));
vi.mock("firebase/auth", () => ({
  indexedDBLocalPersistence: {},
  initializeAuth: () => auth,
  isSignInWithEmailLink: () => false,
  onIdTokenChanged: (_: unknown, changed: (user: null) => void) => {
    auth.changed = changed;
    return () => undefined;
  },
  signOut: async () => undefined,
}));

const { createFirebaseAdapter } = await import("./firebase");
const { config } = await import("@/config");

/** The saved sign-in as the SDK keeps it, or none. */
async function saved(
  token: { accessToken: string; expirationTime: number } | null,
  uid = "asha",
): Promise<void> {
  await new Promise<void>((resolve) => {
    indexedDB.deleteDatabase("firebaseLocalStorageDb").onsuccess = () => resolve();
  });
  if (token === null) {
    return;
  }
  const db = await new Promise<IDBDatabase>((resolve) => {
    const open = indexedDB.open("firebaseLocalStorageDb", 1);
    open.onupgradeneeded = () =>
      open.result.createObjectStore("firebaseLocalStorage", { keyPath: "fbase_key" });
    open.onsuccess = () => resolve(open.result);
  });
  await new Promise<void>((resolve) => {
    const write = db.transaction("firebaseLocalStorage", "readwrite");
    write.objectStore("firebaseLocalStorage").put({
      fbase_key: `firebase:authUser:${config.firebase.apiKey}:[DEFAULT]`,
      value: { uid, stsTokenManager: token },
    });
    write.oncomplete = () => resolve();
  });
  db.close();
}

describe("the Firebase adapter", () => {
  beforeEach(async () => {
    auth.currentUser = null;
    await saved(null);
  });

  it("sends the saved token while the SDK is still asking who's here", async () => {
    auth.ready = new Promise<void>(() => {});
    await saved({ accessToken: "saved", expirationTime: Date.now() + 30 * 60_000 });

    await expect(createFirebaseAdapter().getIdToken(false)).resolves.toBe("saved");
  });

  it("waits for the SDK when the saved token is about to end, or a fresh one is asked for", async () => {
    auth.ready = Promise.resolve();
    await saved({ accessToken: "old", expirationTime: Date.now() + 30_000 });
    await expect(createFirebaseAdapter().getIdToken(false)).resolves.toBeNull();

    await saved({ accessToken: "saved", expirationTime: Date.now() + 30 * 60_000 });
    await expect(createFirebaseAdapter().getIdToken(true)).resolves.toBeNull();
  });

  it("asks the SDK, not storage, once it knows who's here", async () => {
    auth.ready = Promise.resolve();
    auth.currentUser = { getIdToken: async () => "current" };
    await saved({ accessToken: "saved", expirationTime: Date.now() + 30 * 60_000 });

    await expect(createFirebaseAdapter().getIdToken(false)).resolves.toBe("current");
  });

  it("says whose sign-in is saved while the SDK is still checking it, their token good or not", async () => {
    await saved({ accessToken: "old", expirationTime: Date.now() - 60_000 });
    const states: unknown[] = [];

    createFirebaseAdapter().watch((state) => states.push(state));

    await vi.waitFor(() => expect(states).toEqual([{ status: "loading", uid: "asha" }]));
    auth.changed?.(null);
    expect(states.at(-1)).toEqual({ status: "signed-out", reason: null });
  });

  it("says nothing of a saved sign-in there isn't, nor once the SDK has spoken", async () => {
    const states: unknown[] = [];
    createFirebaseAdapter().watch((state) => states.push(state));
    await saved({ accessToken: "saved", expirationTime: Date.now() + 30 * 60_000 });
    createFirebaseAdapter().watch((state) => states.push(state));
    auth.changed?.(null);
    await new Promise((resolve) => setTimeout(resolve, 20));

    expect(states).toEqual([{ status: "signed-out", reason: null }]);
  });

  it("waits for the saved sign-in before saying there's no token", async () => {
    let restore = () => {};
    auth.ready = new Promise<void>((resolve) => {
      restore = () => {
        auth.currentUser = { getIdToken: async () => "token" };
        resolve();
      };
    });
    const adapter = createFirebaseAdapter();

    const token = adapter.getIdToken(false);
    restore();

    // Asked before IndexedDB was read, someone signed in must still get their token, not be signed out as expired.
    await expect(token).resolves.toBe("token");
  });

  it("has no token for someone who isn't signed in", async () => {
    auth.ready = Promise.resolve();
    await expect(createFirebaseAdapter().getIdToken(false)).resolves.toBeNull();
  });
});
