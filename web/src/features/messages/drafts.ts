import { authStore } from "@/auth";

/**
 * What's been typed and not sent, kept in this browser for each conversation, under the account that typed it, and
 * cleared at sign-out (ADR 0082). Where storage is blocked there are no drafts, and nothing else is different.
 */
const PREFIX = "idleo-draft:";

function keyOf(threadId: string): string | null {
  const state = authStore.getState();
  return state.status === "signed-in" ? `${PREFIX}${state.user.uid}:${threadId}` : null;
}

export function readDraft(threadId: string): string {
  try {
    const key = keyOf(threadId);
    return key ? (localStorage.getItem(key) ?? "") : "";
  } catch {
    return "";
  }
}

export function writeDraft(threadId: string, text: string): void {
  try {
    const key = keyOf(threadId);
    if (!key) {
      return;
    }
    if (text.trim() === "") {
      localStorage.removeItem(key);
    } else {
      localStorage.setItem(key, text);
    }
  } catch {
    // Storage is blocked or full: the words stay in the box, and nowhere else.
  }
}

export function clearDrafts(): void {
  try {
    Object.keys(localStorage)
      .filter((key) => key.startsWith(PREFIX))
      .forEach((key) => localStorage.removeItem(key));
  } catch {
    // Storage is blocked: nothing was kept.
  }
}

// From the first time this is loaded, for as long as the page lives: signing out leaves no draft behind.
authStore.subscribe(() => {
  if (authStore.getState().status === "signed-out") {
    clearDrafts();
  }
});
