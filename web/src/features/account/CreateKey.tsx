import { SettingsSection } from "./SettingsSection";
import { useRef, useState } from "react";
import { ApiError } from "@/api/errors";
import { useCreateKey, type CreatedApiKey } from "@/api/keys";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { CopyButton } from "@/components/ui/CopyButton";
import { Field } from "@/components/ui/Field";
import { RadioGroup } from "@/components/ui/Inputs";
import { problemMessage } from "@/lib/problems";
import { ConfirmWithPasskey } from "./ConfirmWithPasskey";

const MAX_NAME = 60;

/** What's wrong with a key's name before it's sent, or undefined: 1 to 60 characters once the spaces are gone. */
export function keyNameProblem(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed.length === 0) {
    return "Give the key a name, so you know what it's for.";
  }
  return trimmed.length > MAX_NAME ? `Use at most ${MAX_NAME} characters.` : undefined;
}

/**
 * "Create a key": a name and a scope. The new key is shown once, here, with Copy and a plain warning that it won't be
 * shown again. It lives only in this component's state: not in the query cache, not in storage, and gone when
 * "Done" is pressed or the page is left.
 */
export function CreateKey() {
  const create = useCreateKey();
  const [name, setName] = useState("");
  const [scope, setScope] = useState<"full" | "read">("full");
  const [flagged, setFlagged] = useState(false);
  const [made, setMade] = useState<CreatedApiKey | null>(null);
  // The key belongs to the form as it stands: pressing again, or a retry after a lost answer, sends the same one.
  const attempt = useRef<{ body: string; key: string } | null>(null);
  const problem = flagged ? keyNameProblem(name) : undefined;

  const submit = async () => {
    setFlagged(true);
    if (keyNameProblem(name) !== undefined) {
      return;
    }
    const body = JSON.stringify({ name: name.trim(), scope });
    if (attempt.current?.body !== body) {
      attempt.current = { body, key: crypto.randomUUID() };
    }
    try {
      const created = await create.mutateAsync({
        name: name.trim(),
        scope,
        idempotencyKey: attempt.current.key,
      });
      setMade(created);
      attempt.current = null;
      setName("");
      setFlagged(false);
      // The mutation holds its answer too, which is the key: it isn't kept.
      create.reset();
    } catch {
      // The error shows from the mutation's state; the same key is kept for the next try.
    }
  };

  if (made) {
    return (
      <SettingsSection id="new-key-title" title="Your new key" rows={false}>
        <p className="text-card font-semibold">Made &ldquo;{made.name}&rdquo;</p>
        <Banner tone="warning">Copy it now. You won&apos;t see it again.</Banner>
        <p
          className="rounded-control bg-surface-2 p-4 text-small break-all select-all tabular"
          data-testid="new-key"
        >
          {made.key}
        </p>
        <div className="flex flex-wrap gap-2">
          {/* Its own each time, so a new key never starts out "Copied". */}
          <CopyButton key={made.key} text={made.key} label="Copy key" />
          <Button onClick={() => setMade(null)} data-testid="done">
            Done
          </Button>
        </div>
      </SettingsSection>
    );
  }

  return (
    <SettingsSection
      id="create-key-title"
      title="Create a key"
      rows={false}
      description="It lets the command line, scripts and the SDK act as you."
    >
      <form
        noValidate
        aria-label="Create a key"
        className="flex flex-col gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <div className="flex flex-col gap-4 md:flex-row">
          <Field
            className="flex-1"
            label="Name"
            name="name"
            value={name}
            maxLength={MAX_NAME + 20}
            placeholder="CI on my laptop"
            autoComplete="off"
            error={problem}
            onChange={(event) => {
              setName(event.target.value);
              create.reset();
            }}
          />
          <RadioGroup
            legend="Access"
            options={[
              { value: "full", label: "Full access" },
              { value: "read", label: "Read only" },
            ]}
            inputProps={(value) => ({
              name: "scope",
              checked: scope === value,
              onChange: () => setScope(value as "full" | "read"),
            })}
          />
        </div>
        <p className="text-small text-ink-subtle">
          Full access can start, stop and cancel sessions and revoke keys. Read only can only look.
        </p>
        {create.isError && <Banner tone="danger">{problemMessage(create.error)}</Banner>}
        {/* A key needs a fresh sign-in: a passkey here proves one, and the same request goes again. */}
        {create.error instanceof ApiError && create.error.type === "/problems/fresh-sign-in-required" && (
          <ConfirmWithPasskey onConfirmed={() => void submit()} />
        )}
        <Button type="submit" busy={create.isPending} className="self-end">
          Create key
        </Button>
      </form>
    </SettingsSection>
  );
}
