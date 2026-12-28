import "fake-indexeddb/auto";
import { beforeEach, describe, expect, it, vi } from "vitest";

/** Firebase's auth as a page starts: nobody until the saved sign-in has been read from IndexedDB. */
const auth = vi.hoisted(() => {
  const state = {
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
  onIdTokenChanged: () => () => undefined,
  signOut: async () => undefined,
}));

const { createFirebaseAdapter } = await import("./firebase");
const { config } = await import("@/config");

/** The saved sign-in as the SDK keeps it, or none. */
async function saved(token: { accessToken: string; expirationTime: number } | null): Promise<void> {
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
      value: { stsTokenManager: token },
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
