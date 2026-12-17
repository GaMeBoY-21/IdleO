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

describe("the Firebase adapter", () => {
  beforeEach(() => {
    auth.currentUser = null;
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
