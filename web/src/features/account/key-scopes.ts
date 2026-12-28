import type { ApiKey } from "@/api/keys";

/** What an API key may be allowed, one at a time (ADR 0088): the server's scopes, in the order Custom lists them, in words. */
export const KEY_SCOPES = {
  "gpu:read": "See GPUs, prices and your laptops",
  "gpu:write": "Pause, resume, rename and test your laptops",
  "session:read": "See sessions, their logs and your notices",
  "session:write": "Rent, stop and cancel sessions",
  "files:read": "Download uploads and outputs",
  "files:write": "Upload and delete files",
  "billing:read": "See your credit, charges, invoices and earnings",
  "images:read": "See your own images and their checks",
  "images:write": "Add and remove your own images",
  messages: "Read and send messages, and write to us",
} as const;

export type KeyScope = keyof typeof KEY_SCOPES;

/** Everything a job needs, from looking for a GPU to fetching what it made, and nothing about money. */
export const RUN_JOBS: KeyScope[] = [
  "gpu:read",
  "session:read",
  "session:write",
  "files:read",
  "files:write",
  "images:read",
];

/** The three ready choices and Custom; what each asks the server for. */
export type KeyChoice = "read" | "run" | "full" | "custom";

export const KEY_CHOICES: { value: KeyChoice; label: string; means: string }[] = [
  { value: "read", label: "Look only", means: "It can see everything a key can see, and change nothing." },
  {
    value: "run",
    label: "Run jobs",
    means: "It can find a GPU, send files, rent and stop sessions, and fetch what they made.",
  },
  {
    value: "full",
    label: "Everything",
    means: "It can do everything a key can do, including messages and your laptops.",
  },
  { value: "custom", label: "Custom", means: "It can do only what you turn on here." },
];

/** What no key can do, whatever it's allowed (ADR 0088): the server's list, in one line. */
export const NEVER_BY_KEY =
  "No key can add money, touch payouts, your PAN or how you sign in, make another key, save a secret or delete your account.";

/** What a key may do, for its row in the list. */
export function accessOf(key: Pick<ApiKey, "access" | "scopes">): string {
  if (key.access === "read") {
    return "Look only";
  }
  if (key.access === "full") {
    return "Everything";
  }
  const runsJobs =
    key.scopes.length === RUN_JOBS.length && RUN_JOBS.every((scope) => key.scopes.includes(scope));
  return runsJobs ? "Run jobs" : "Custom";
}

/** The scopes in words; one this page doesn't know yet shows as the server names it. */
export const scopeWords = (scopes: string[]): string[] =>
  scopes.map((scope) => (KEY_SCOPES as Record<string, string>)[scope] ?? scope);

const DAY_MS = 86_400_000;
export const UNUSED_DAYS = 90;

/** Whether nothing has used the key for 90 days, which is when it's worth revoking. */
export const longUnused = (key: Pick<ApiKey, "createdAt" | "lastUsedAt">, now: number): boolean =>
  now - Date.parse(key.lastUsedAt ?? key.createdAt) > UNUSED_DAYS * DAY_MS;

/** When a key made now stops working, for each choice; null for never. */
export const endOf = (days: string, now: number): string | null =>
  days === "never" ? null : new Date(now + Number(days) * DAY_MS).toISOString();
