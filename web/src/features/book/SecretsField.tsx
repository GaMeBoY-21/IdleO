import { useFormContext, useFormState } from "react-hook-form";
import { useSecrets } from "@/api/secrets";
import { SecretWarning } from "@/components/SecretWarning";
import { AppLink } from "@/components/ui/AppLink";
import { Switch } from "@/components/ui/Inputs";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ErrorState } from "@/components/ui/States";
import type { BookValues, SecretChoice } from "./form";

/**
 * Advanced: which saved secrets the job gets (ADR 0088), each as a file in its memory and, if asked, as a variable too. What the
 * laptop's owner could do is said here, where it's decided. A secret chosen earlier and deleted since stays listed, off, until
 * it's taken out, so Run again never fails for a name nobody can see.
 */
export function SecretsField() {
  const form = useFormContext<BookValues>();
  const { errors } = useFormState({ control: form.control });
  const secrets = useSecrets();
  const chosen = form.watch("secrets");
  const set = (next: SecretChoice[]) =>
    form.setValue("secrets", next, { shouldDirty: true, shouldValidate: true });
  const saved = secrets.data?.secrets.map((secret) => secret.name) ?? [];
  const gone = secrets.data ? chosen.filter((choice) => !saved.includes(choice.name)) : [];

  return (
    <fieldset className="flex flex-col gap-2" data-testid="secrets">
      <legend className="mb-2 text-small font-medium">Secrets</legend>
      {secrets.data ? (
        saved.length === 0 && gone.length === 0 ? (
          <p className="text-small text-ink-subtle">
            None saved. If your job needs a token, <SecretsLink>save it in Account</SecretsLink>.
          </p>
        ) : (
          <>
            {[...saved, ...gone.map((choice) => choice.name)].map((name) => {
              const choice = chosen.find((each) => each.name === name);
              const others = chosen.filter((each) => each.name !== name);
              return (
                <div key={name} className="flex flex-col gap-1">
                  <Switch
                    label={name}
                    name={`secret-${name}`}
                    checked={choice !== undefined}
                    hint={
                      saved.includes(name)
                        ? choice && `Your job reads it from the file /run/secrets/${name}.`
                        : "You've deleted this secret. Turn it off, or save it again in Account."
                    }
                    onChange={(event) =>
                      set(event.target.checked ? [...others, { name, variable: false }] : others)
                    }
                  />
                  {choice && saved.includes(name) && (
                    <Switch
                      className="ps-4"
                      label={`Also as the variable ${name}`}
                      name={`variable-${name}`}
                      checked={choice.variable}
                      hint="Most libraries look for a token there, Hugging Face's too."
                      onChange={(event) => set([...others, { name, variable: event.target.checked }])}
                    />
                  )}
                </div>
              );
            })}
            {chosen.length > 0 && <SecretWarning />}
            <p className="text-small text-ink-subtle">
              <SecretsLink>Your secrets</SecretsLink>
            </p>
          </>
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
          <SkeletonLine size="small" width="w-1/2" />
        </div>
      )}
      {errors.secrets?.message && (
        <p role="alert" className="text-caption text-danger">
          {errors.secrets.message}
        </p>
      )}
    </fieldset>
  );
}

function SecretsLink({ children }: { children: string }) {
  return (
    <AppLink href="/account/secrets/" className="underline">
      {children}
    </AppLink>
  );
}
