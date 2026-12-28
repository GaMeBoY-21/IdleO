/**
 * What the Firebase SDK has saved of who is signed in, for the moments before it says so itself. On every page load the SDK
 * first asks Google whether the saved account still stands (accounts:lookup, 0.3 to 0.6 s from India, measured), and
 * until that answers it has no user and no token, so every screen's first frame and first request waited on it. The token
 * is the very one it goes on to use: it's good until it says, and our API judges it either way. The saved sign-in is only
 * read, never kept or changed, and where it isn't found as expected (signed out, or another version of the SDK keeps it
 * elsewhere) there's none here and the caller waits for the SDK.
 */

const DATABASE = "firebaseLocalStorageDb";
const TABLE = "firebaseLocalStorage";
/** A token this close to its end isn't worth sending: the SDK refreshes it. */
const MARGIN_MS = 60_000;

interface SavedUser {
  uid?: unknown;
  stsTokenManager?: { accessToken?: unknown; expirationTime?: unknown };
}

function savedUser(apiKey: string): Promise<SavedUser | null> {
  return new Promise((resolve) => {
    try {
      const open = indexedDB.open(DATABASE);
      // Not there yet: the SDK makes it, never us.
      open.onupgradeneeded = () => open.transaction?.abort();
      open.onerror = () => resolve(null);
      open.onsuccess = () => {
        const db = open.result;
        const done = (user: SavedUser | null) => {
          db.close();
          resolve(user);
        };
        try {
          const get = db.transaction(TABLE).objectStore(TABLE).get(`firebase:authUser:${apiKey}:[DEFAULT]`);
          get.onsuccess = () => done((get.result as { value?: SavedUser } | undefined)?.value ?? null);
          get.onerror = () => done(null);
        } catch {
          done(null);
        }
      };
    } catch {
      // Storage is blocked.
      resolve(null);
    }
  });
}

/** Whose sign-in is saved here, whether or not their token is still good: null when no one's is. */
export async function savedUid(apiKey: string): Promise<string | null> {
  const uid = (await savedUser(apiKey))?.uid;
  return typeof uid === "string" ? uid : null;
}

/** The saved ID token while it has a minute or more to run, or null. */
export async function savedIdToken(apiKey: string): Promise<string | null> {
  const token = (await savedUser(apiKey))?.stsTokenManager;
  return typeof token?.accessToken === "string" &&
    typeof token.expirationTime === "number" &&
    token.expirationTime - Date.now() > MARGIN_MS
    ? token.accessToken
    : null;
}
