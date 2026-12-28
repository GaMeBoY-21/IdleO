import { useState } from "react";
import { ApiError } from "@/api/errors";
import { useRemoveSecret, useSaveSecret, useSecrets, type SavedSecret } from "@/api/secrets";
import { SecretWarning } from "@/components/SecretWarning";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { Field } from "@/components/ui/Field";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { useAfterPaint } from "@/lib/after-first-screen";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";
import { ConfirmWithPasskey } from "./ConfirmWithPasskey";
import { SettingsSection } from "./SettingsSection";

const NAME = /^[A-Z][A-Z0-9_]{0,63}$/;
/** Shorter than this, a value can't be hidden in a log without hiding ordinary words (the server's JobSecrets.SHORTEST). */
const SHORTEST = 8;

/** What's wrong with a secret's name before it's sent, or undefined. */
export const secretNameProblem = (name: string): string | undefined =>
  NAME.test(name) ? undefined : "Use capital letters, digits and _, starting with a letter, like HF_TOKEN.";

export const secretValueProblem = (value: string): string | undefined =>
  value.trim().length >= SHORTEST ? undefined : `Paste the whole token: at least ${SHORTEST} characters.`;

/**
 * Account → Secrets (ADR 0088): tokens a job needs, saved by name. A value is typed once and never shown again, not even here; a
 * booking names the ones its job gets. The same name again puts a new value in its place.
 */
export function Secrets() {
  useTitle("Secrets");
  const painted = useAfterPaint();
  const secrets = useSecrets(painted);
  const since = staleSince(secrets);
  const off = secrets.data?.available === false;

  return (
    <AccountFrame trail={[{ label: "Account", href: "/account/" }]} title="Secrets">
      {since !== null && <StaleNotice updatedAt={since} />}
      {off && <Banner tone="info">Secrets can&apos;t be saved or used just now. Try again later.</Banner>}
      <SaveSecret disabled={off} />
      <SettingsSection
        id="secrets-title"
        title="Your secrets"
        rows={false}
        description="Only their names: nobody can read a value back, you included."
      >
        {secrets.data ? (
          secrets.data.secrets.length === 0 ? (
            <EmptyState panel title="No secrets yet">
              Save one above, then choose it under Advanced when you rent a GPU.
            </EmptyState>
          ) : (
            <DataTable fixed caption="Your secrets" columns={COLUMNS}>
              {secrets.data.secrets.map((secret) => (
                <SecretRow key={secret.name} secret={secret} />
              ))}
            </DataTable>
          )
        ) : secrets.isError ? (
          <ErrorState
            error={secrets.error}
            what="your secrets"
            onRetry={() => void secrets.refetch()}
            retrying={secrets.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading your secrets">
            <DataTable fixed caption="Your secrets" columns={COLUMNS}>
              {[0, 1].map((row) => (
                <DataRow key={row}>
                  <DataCell>
                    <SkeletonLine size="small" width="w-32" />
                  </DataCell>
                  <DataCell className="hidden md:table-cell" />
                  <DataCell />
                  <DataCell />
                </DataRow>
              ))}
            </DataTable>
          </div>
        )}
      </SettingsSection>
    </AccountFrame>
  );
}

const COLUMNS = [
  { label: "Name" },
  { label: "Saved", width: "w-32", wide: true },
  { label: "Last used", width: "w-28" },
  { label: "Action", width: "w-28", hidden: true },
];

/** One secret by its name; Remove is asked twice, in place. */
function SecretRow({ secret }: { secret: SavedSecret }) {
  const remove = useRemoveSecret();
  const [sure, setSure] = useState(false);
  return (
    <DataRow>
      <DataCell>
        <span className="block truncate font-mono text-small text-ink" title={secret.name} translate="no">
          {secret.name}
        </span>
        {remove.isError && (
          <span role="alert" className="text-caption text-danger">
            {problemMessage(remove.error)}
          </span>
        )}
      </DataCell>
      <DataCell className="hidden whitespace-nowrap text-ink-subtle md:table-cell">
        <RelativeTime value={secret.setAt} />
      </DataCell>
      <DataCell className="whitespace-nowrap text-ink-subtle">
        {secret.lastUsedAt ? <RelativeTime value={secret.lastUsedAt} /> : "never used"}
      </DataCell>
      <DataCell className="text-end">
        <Button
          variant="ghost"
          busy={remove.isPending}
          aria-label={`${sure ? "Remove it" : "Remove"}: ${secret.name}`}
          data-state={sure ? "sure" : undefined}
          onClick={() => (sure ? remove.mutate(secret.name) : setSure(true))}
        >
          {sure ? "Remove it" : "Remove"}
        </Button>
      </DataCell>
    </DataRow>
  );
}

function SaveSecret({ disabled }: { disabled: boolean }) {
  const save = useSaveSecret();
  const [name, setName] = useState("");
  const [value, setValue] = useState("");
  const [flagged, setFlagged] = useState(false);
  const [saved, setSaved] = useState<string | null>(null);
  const refused = (field: string) =>
    save.error instanceof ApiError
      ? save.error.errors.find((error) => error.field === field)?.detail
      : undefined;

  const submit = async () => {
    setFlagged(true);
    if (secretNameProblem(name) !== undefined || secretValueProblem(value) !== undefined) {
      return;
    }
    try {
      await save.mutateAsync({ name, value: value.trim() });
      // The value isn't kept anywhere on this page once it's saved: not in the field, not in the mutation.
      save.reset();
      setValue("");
      setName("");
      setFlagged(false);
      setSaved(name);
    } catch {
      // The error shows from the mutation's state, and what was typed stays for the next try.
    }
  };

  return (
    <SettingsSection
      id="save-secret-title"
      title="Save a secret"
      rows={false}
      description="A token your job needs, such as Hugging Face's for a private model."
    >
      <form
        noValidate
        aria-label="Save a secret"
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
            placeholder="HF_TOKEN"
            autoComplete="off"
            autoCapitalize="characters"
            spellCheck={false}
            error={flagged ? (secretNameProblem(name) ?? refused("name")) : undefined}
            onChange={(event) => {
              setName(event.target.value.toUpperCase());
              setSaved(null);
              save.reset();
            }}
          />
          <Field
            className="flex-1"
            label="Value"
            name="value"
            type="password"
            value={value}
            autoComplete="off"
            spellCheck={false}
            // Password managers offer to save what's typed in a password field: this isn't theirs to keep.
            data-1p-ignore
            data-lpignore="true"
            error={flagged ? (secretValueProblem(value) ?? refused("value")) : undefined}
            onChange={(event) => {
              setValue(event.target.value);
              setSaved(null);
              save.reset();
            }}
          />
        </div>
        <SecretWarning />
        {saved !== null && (
          <p role="status" className="text-small" data-testid="secret-saved">
            Saved {saved}. Choose it under Advanced when you rent a GPU.
          </p>
        )}
        {save.isError && refused("name") === undefined && refused("value") === undefined && (
          <Banner tone="danger">{problemMessage(save.error)}</Banner>
        )}
        {save.error instanceof ApiError && save.error.type === "/problems/fresh-sign-in-required" && (
          <ConfirmWithPasskey onConfirmed={() => void submit()} />
        )}
        <Button type="submit" busy={save.isPending} disabled={disabled} className="self-end">
          Save secret
        </Button>
      </form>
    </SettingsSection>
  );
}
