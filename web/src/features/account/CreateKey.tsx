import { SettingsSection } from "./SettingsSection";
import { useRef, useState } from "react";
import { ApiError } from "@/api/errors";
import { useCreateKey, type CreatedApiKey, type NewApiKey } from "@/api/keys";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { CopyButton } from "@/components/ui/CopyButton";
import { Field } from "@/components/ui/Field";
import { RadioGroup, Select, Switch } from "@/components/ui/Inputs";
import { currencySign, moneyStep, parseMoney } from "@/lib/money";
import { problemMessage } from "@/lib/problems";
import { ConfirmWithPasskey } from "./ConfirmWithPasskey";
import {
  endOf,
  KEY_CHOICES,
  KEY_SCOPES,
  NEVER_BY_KEY,
  RUN_JOBS,
  type KeyChoice,
  type KeyScope,
} from "./key-scopes";

const MAX_NAME = 60;

/** What's wrong with a key's name before it's sent, or undefined: 1 to 60 characters once the spaces are gone. */
export function keyNameProblem(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed.length === 0) {
    return "Give the key a name, so you know what it's for.";
  }
  return trimmed.length > MAX_NAME ? `Use at most ${MAX_NAME} characters.` : undefined;
}

/** What's wrong with a monthly limit as typed, or undefined; empty is no limit. */
export const limitProblem = (typed: string): string | undefined =>
  typed.trim() === "" || (parseMoney(typed) ?? 0) >= 1
    ? undefined
    : "Enter an amount, like 500, or leave it empty.";

/**
 * "Create a key": a name, what it may do (three ready choices, or scope by scope), when it stops working and what it may spend in a
 * month (ADR 0088). The new key is shown once, here, with Copy and a plain warning that it won't be
 * shown again. It lives only in this component's state: not in the query cache, not in storage, and gone when
 * "Done" is pressed or the page is left.
 */
export function CreateKey() {
  const create = useCreateKey();
  const [name, setName] = useState("");
  const [choice, setChoice] = useState<KeyChoice>("run");
  const [custom, setCustom] = useState<KeyScope[]>([]);
  const [days, setDays] = useState("90");
  const [limit, setLimit] = useState("");
  const [flagged, setFlagged] = useState(false);
  const [made, setMade] = useState<CreatedApiKey | null>(null);
  // The key belongs to the form as it stands: pressing again, or a retry after a lost answer, sends the same one.
  const attempt = useRef<{ answers: string; body: NewApiKey; key: string } | null>(null);
  const problem = flagged ? keyNameProblem(name) : undefined;

  const submit = async () => {
    setFlagged(true);
    const nothing = choice === "custom" && custom.length === 0;
    if (keyNameProblem(name) !== undefined || limitProblem(limit) !== undefined || nothing) {
      return;
    }
    const answers = JSON.stringify({ name: name.trim(), choice, custom, days, limit });
    if (attempt.current?.answers !== answers) {
      const ends = endOf(days, Date.now());
      const most = parseMoney(limit);
      attempt.current = {
        answers,
        key: crypto.randomUUID(),
        body: {
          name: name.trim(),
          ...(choice === "read" || choice === "full"
            ? { scope: choice }
            : { scopes: choice === "run" ? RUN_JOBS : custom }),
          ...(ends === null ? {} : { expiresAt: ends }),
          ...(most === null ? {} : { monthlyLimit: most }),
        },
      };
    }
    try {
      const created = await create.mutateAsync({
        ...attempt.current.body,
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
        <div className="flex flex-col gap-4">
          <Field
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
            hint={KEY_CHOICES.find((each) => each.value === choice)?.means}
            options={KEY_CHOICES}
            inputProps={(value) => ({
              name: "scope",
              checked: choice === value,
              onChange: () => setChoice(value as KeyChoice),
            })}
          />
          {choice === "custom" && (
            <fieldset className="flex flex-col gap-2" data-testid="scopes">
              <legend className="sr-only">What it can do</legend>
              {(Object.entries(KEY_SCOPES) as [KeyScope, string][]).map(([value, label]) => (
                <Switch
                  key={value}
                  label={label}
                  name={value}
                  checked={custom.includes(value)}
                  onChange={(event) =>
                    setCustom(
                      event.target.checked ? [...custom, value] : custom.filter((each) => each !== value),
                    )
                  }
                />
              ))}
              {flagged && custom.length === 0 && (
                <p role="alert" className="text-caption text-danger">
                  Turn on at least one.
                </p>
              )}
            </fieldset>
          )}
          <div className="flex flex-col gap-4 md:flex-row">
            <Select
              className="flex-1"
              label="Stops working"
              name="ends"
              value={days}
              onChange={(event) => setDays(event.target.value)}
            >
              <option value="30">In 30 days</option>
              <option value="90">In 90 days (suggested)</option>
              <option value="365">In a year</option>
              <option value="never">Never</option>
            </Select>
            <Field
              className="flex-1"
              label={`Monthly spending limit, ${currencySign()} (optional)`}
              name="limit"
              type="number"
              inputMode="decimal"
              min="0"
              step={moneyStep()}
              value={limit}
              hint="A session counts at its whole budget until it ends."
              error={flagged ? limitProblem(limit) : undefined}
              onChange={(event) => setLimit(event.target.value)}
            />
          </div>
        </div>
        <p className="text-small text-ink-subtle">{NEVER_BY_KEY}</p>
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
