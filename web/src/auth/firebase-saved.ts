/**
 * The ID token the Firebase SDK has saved, for the moments before it says who's signed in. On every page load the SDK
 * first asks Google whether the saved account still stands (accounts:lookup, 0.3 to 0.6 s from India, measured), and
 * until that answers it has no user and no token, so every screen's first request waited on it. This is the very token
 * it goes on to use: it's good until it says, and our API judges it either way. It is only read, never kept or changed,
 * and where it isn't found as expected (signed out, expired, or another version of the SDK keeps it elsewhere) there's
 * none here and the caller waits for the SDK.
 */

const DATABASE = "firebaseLocalStorageDb";
const TABLE = "firebaseLocalStorage";
/** A token this close to its end isn't worth sending: the SDK refreshes it. */
const MARGIN_MS = 60_000;

type Saved =
  { value?: { stsTokenManager?: { accessToken?: unknown; expirationTime?: unknown } } } | undefined;

export function savedIdToken(apiKey: string): Promise<string | null> {
  return new Promise((resolve) => {
    try {
      const open = indexedDB.open(DATABASE);
      // Not there yet: the SDK makes it, never us.
      open.onupgradeneeded = () => open.transaction?.abort();
      open.onerror = () => resolve(null);
      open.onsuccess = () => {
        const db = open.result;
        const done = (token: string | null) => {
          db.close();
          resolve(token);
        };
        try {
          const get = db.transaction(TABLE).objectStore(TABLE).get(`firebase:authUser:${apiKey}:[DEFAULT]`);
          get.onsuccess = () => {
            const token = (get.result as Saved)?.value?.stsTokenManager;
            done(
              typeof token?.accessToken === "string" &&
                typeof token.expirationTime === "number" &&
                token.expirationTime - Date.now() > MARGIN_MS
                ? token.accessToken
                : null,
            );
          };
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
