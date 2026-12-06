import { CopyButton } from "@/components/ui/CopyButton";
import { Tile } from "@/components/ui/Tile";
import { siteLink } from "@/lib/site-links";

/** The Python SDK's first session, as the SDK's own reference starts (docs/site/generated/sdk.md). */
export const SDK_SNIPPET = `from idleo import Client

session = Client().sessions.run("cuda-smoke-test", max_spend_paise=500)
session.wait()`;

/**
 * For developers (ADR 0058): the same sessions from Python or a terminal, with an API key. The snippet has a Copy
 * button, then where the docs and the keys are. Shown once a renter has run something; a new one starts in the browser.
 */
export function DevelopersPanel() {
  return (
    <Tile size="lg" aria-labelledby="developers-title" className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h2 id="developers-title" className="text-section">
          From your code
        </h2>
        <p className="text-small text-ink-muted">
          Run the same sessions from Python or a terminal, with an API key.
        </p>
      </div>
      {/* Wrapped, never scrolled sideways: nothing in it is out of reach of a keyboard. */}
      <pre className="rounded-control border border-hairline bg-canvas p-4 font-mono text-caption break-words whitespace-pre-wrap text-ink-muted">
        <code>{SDK_SNIPPET}</code>
      </pre>
      <div className="flex flex-wrap items-center gap-4">
        <CopyButton text={SDK_SNIPPET} label="Copy the snippet" />
        <a
          href={siteLink("/docs/sdk/")}
          className="text-small text-ink-subtle underline-offset-4 hover:text-ink hover:underline"
        >
          The SDK&apos;s docs
        </a>
        <a
          href="/account/keys/"
          className="text-small text-ink-subtle underline-offset-4 hover:text-ink hover:underline"
        >
          API keys
        </a>
      </div>
    </Tile>
  );
}
