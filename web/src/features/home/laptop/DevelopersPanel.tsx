import { SectionHeader } from "@/components/ui/Headers";
import { CopyButton } from "@/components/ui/CopyButton";
import { siteLink } from "@/lib/site-links";

/** The Python SDK's first session, as the SDK's own reference starts (docs/site/generated/sdk.md). */
export const SDK_SNIPPET = `from idleo import Client

session = Client().sessions.run(
    "cuda-smoke-test", max_spend_paise=500
)
session.wait()`;

/**
 * For developers (ADR 0058): the same sessions from Python or a terminal, with an API key. The snippet has a Copy
 * button, then where the docs and the keys are. Shown once a renter has run something; a new one starts in the browser.
 */
export function DevelopersPanel() {
  return (
    <section aria-labelledby="developers-title" className="flex min-w-0 flex-col gap-2">
      <SectionHeader
        id="developers-title"
        action={<CopyButton text={SDK_SNIPPET} label="Copy" variant="ghost" />}
      >
        From your code
      </SectionHeader>
      {/* Wrapped, never scrolled sideways: nothing in it is out of reach of a keyboard. */}
      <pre className="rounded-card border border-hairline bg-surface-1 p-4 font-mono text-caption break-words whitespace-pre-wrap text-ink-muted">
        <code>{SDK_SNIPPET}</code>
      </pre>
      <p className="text-small text-ink-subtle">
        The same sessions from Python or a terminal, with an{" "}
        <a href="/account/keys/" className="text-ink underline underline-offset-4">
          API key
        </a>
        .{" "}
        <a href={siteLink("/docs/sdk/")} className="text-ink underline underline-offset-4">
          Read the SDK&apos;s docs
        </a>
      </p>
    </section>
  );
}
