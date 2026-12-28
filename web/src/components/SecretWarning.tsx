/** Where Hugging Face says how to make a token for one thing only. */
const FINE_GRAINED = "https://huggingface.co/docs/hub/security-tokens";

/**
 * The truth about a job's secret (ADR 0088), beside every field that takes one: the laptop is its owner's, so nothing we do can
 * keep a value from them while the job uses it.
 */
export function SecretWarning() {
  return (
    <p className="max-w-prose text-small text-ink-muted" data-testid="secret-warning">
      The laptop&apos;s owner could read a secret while your job runs. Use a token that can only read, only
      what this job needs, and revoke it afterwards: Hugging Face calls these{" "}
      <a href={FINE_GRAINED} target="_blank" rel="noreferrer" className="underline">
        fine-grained tokens
      </a>
      . Never a password or a cloud admin key.
    </p>
  );
}
