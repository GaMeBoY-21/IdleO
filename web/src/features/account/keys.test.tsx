import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/api/errors";
import type { CreatedApiKey } from "@/api/keys";
import { CreateKey, keyNameProblem } from "./CreateKey";
import { accessOf, endOf, longUnused, RUN_JOBS } from "./key-scopes";

const create = vi.hoisted(() => ({
  mutateAsync: vi.fn(),
  reset: vi.fn(),
  isPending: false,
  isError: false,
  error: null as Error | null,
}));

vi.mock("@/api/keys", () => ({ useCreateKey: () => create }));
const proveWithPasskey = vi.hoisted(() => vi.fn());
vi.mock("@/api/ways-in", () => ({ proveWithPasskey }));
vi.mock("@/lib/webauthn", () => ({ passkeysAvailable: () => true }));

const made: CreatedApiKey = {
  id: "01a12ffa-246f-759d-8178-69cc2a07b3ce",
  name: "ci-box",
  prefix: "idleo_k3j9x2mq",
  scope: "full",
  access: "full",
  scopes: [],
  createdAt: "2026-10-12T10:00:00Z",
  key: "idleo_k3j9x2mq" + "a".repeat(44),
};

beforeEach(() => {
  create.mutateAsync.mockReset();
  create.reset.mockReset();
  create.isError = false;
  create.error = null;
});

describe("a key's name", () => {
  it("is one to sixty characters once the spaces around it are gone", () => {
    expect(keyNameProblem("")).toMatch(/Give the key a name/);
    expect(keyNameProblem("   ")).toMatch(/Give the key a name/);
    expect(keyNameProblem("ci")).toBeUndefined();
    expect(keyNameProblem(`  ${"x".repeat(60)}  `)).toBeUndefined();
    expect(keyNameProblem("x".repeat(61))).toBe("Use at most 60 characters.");
  });
});

describe("creating a key", () => {
  it("offers a passkey when the sign-in isn't fresh, then sends the same key again", async () => {
    create.isError = true;
    create.error = ApiError.of(403, {
      type: "/problems/fresh-sign-in-required",
      title: "Sign in again first",
      detail: "Sign in again: making an API key needs a sign-in in the last 10 minutes.",
    });
    proveWithPasskey.mockResolvedValueOnce(undefined);
    create.mutateAsync.mockResolvedValueOnce(made);
    render(<CreateKey />);
    await userEvent.type(screen.getByLabelText("Name"), "ci-box");
    await userEvent.click(screen.getByRole("button", { name: "Confirm with a passkey" }));

    await waitFor(() => expect(create.mutateAsync).toHaveBeenCalledTimes(1));
    expect(create.mutateAsync).toHaveBeenCalledWith(
      expect.objectContaining({ name: "ci-box", scopes: RUN_JOBS }),
    );
  });

  it("asks for a name before sending anything", async () => {
    render(<CreateKey />);
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));
    expect(await screen.findByText(/Give the key a name/)).toBeInTheDocument();
    expect(create.mutateAsync).not.toHaveBeenCalled();
  });

  it("sends the name and the access chosen, and the same Idempotency-Key when the form is the same", async () => {
    create.mutateAsync.mockRejectedValueOnce(new Error("lost")).mockResolvedValueOnce(made);
    render(<CreateKey />);
    await userEvent.type(screen.getByLabelText("Name"), "  ci-box ");
    await userEvent.click(screen.getByLabelText("Look only"));
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));

    expect(create.mutateAsync).toHaveBeenCalledTimes(2);
    const [first, second] = create.mutateAsync.mock.calls.map(([call]) => call as Record<string, string>);
    expect(first).toMatchObject({ name: "ci-box", scope: "read" });
    expect(second!.idempotencyKey).toBe(first!.idempotencyKey);
  });

  it("shows the new key once, with a plain warning, and forgets it when done", async () => {
    create.mutateAsync.mockResolvedValue(made);
    render(<CreateKey />);
    await userEvent.type(screen.getByLabelText("Name"), "ci-box");
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));

    expect(await screen.findByTestId("new-key")).toHaveTextContent(made.key);
    expect(screen.getByText(/You won't see it again/)).toBeInTheDocument();
    // The mutation's own copy of the answer, the key, isn't kept.
    expect(create.reset).toHaveBeenCalled();

    await userEvent.click(screen.getByRole("button", { name: "Done" }));
    expect(screen.queryByText(made.key)).not.toBeInTheDocument();
    expect(screen.getByRole("form", { name: "Create a key" })).toBeInTheDocument();
  });

  it("copies the key", async () => {
    create.mutateAsync.mockResolvedValue(made);
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, "clipboard", { value: { writeText }, configurable: true });
    render(<CreateKey />);
    await userEvent.type(screen.getByLabelText("Name"), "ci-box");
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));
    await userEvent.click(await screen.findByRole("button", { name: "Copy key" }));
    expect(writeText).toHaveBeenCalledWith(made.key);
    expect(await screen.findByRole("button", { name: "Copied" })).toBeInTheDocument();
  });

  it("says in words when it can't be made, and keeps the form", async () => {
    create.isError = true;
    create.error = new (await import("@/api/errors")).ApiError(
      409,
      "/problems/too-many-api-keys",
      null,
      null,
    );
    render(<CreateKey />);
    expect(screen.getByRole("alert")).toHaveTextContent("You have 20 API keys");
    expect(screen.getByRole("form", { name: "Create a key" })).toBeInTheDocument();
  });
});

describe("what a key may do, and until when", () => {
  it("sends only what Custom has on, an end date and a limit, and asks for at least one", async () => {
    create.mutateAsync.mockResolvedValue(made);
    render(<CreateKey />);
    await userEvent.type(screen.getByLabelText("Name"), "watcher");
    await userEvent.click(screen.getByLabelText("Custom"));
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));
    expect(screen.getByText("Turn on at least one.")).toBeInTheDocument();
    expect(create.mutateAsync).not.toHaveBeenCalled();

    await userEvent.click(screen.getByLabelText("See sessions, their logs and your notices"));
    await userEvent.type(screen.getByLabelText(/Monthly spending limit/), "500");
    const before = Date.now();
    await userEvent.click(screen.getByRole("button", { name: "Create key" }));
    const sent = create.mutateAsync.mock.calls[0]![0] as Record<string, unknown>;
    expect(sent).toMatchObject({ name: "watcher", scopes: ["session:read"], monthlyLimit: 50_000 });
    expect(sent).not.toHaveProperty("scope");
    expect(Date.parse(sent["expiresAt"] as string) - before).toBeGreaterThanOrEqual(90 * 86_400_000);
  });

  it("names each kind of key, and says when one has gone 90 days unused", () => {
    expect(accessOf({ access: "read", scopes: [] })).toBe("Look only");
    expect(accessOf({ access: "full", scopes: [] })).toBe("Everything");
    expect(accessOf({ access: "custom", scopes: [...RUN_JOBS].reverse() })).toBe("Run jobs");
    expect(accessOf({ access: "custom", scopes: ["gpu:read"] })).toBe("Custom");
    const now = Date.parse("2026-12-28T00:00:00Z");
    expect(longUnused({ createdAt: "2026-09-01T00:00:00Z" }, now)).toBe(true);
    expect(longUnused({ createdAt: "2026-09-01T00:00:00Z", lastUsedAt: "2026-12-01T00:00:00Z" }, now)).toBe(
      false,
    );
    expect(endOf("never", now)).toBeNull();
  });
});
