import { cn } from "@/lib/cn";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { SettingsSection } from "./SettingsSection";
import { lazy, Suspense, useState } from "react";
import { useApiKeys, useRevokeKey, type ApiKey } from "@/api/keys";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { problemMessage } from "@/lib/problems";
import { useAfterPaint } from "@/lib/after-first-screen";
import { useTitle } from "@/lib/title";
import { CreateKey } from "./CreateKey";

// The sheet (Radix) isn't needed until Revoke is pressed, and loading it with the screen would count against its
// speed budget (ADR 0018).
const RevokeDialog = lazy(() =>
  import("./RevokeDialog").then((module) => ({ default: module.RevokeDialog })),
);

const SCOPES: Record<ApiKey["scope"], string> = { full: "Full access", read: "Read only" };

/**
 * Account → API keys (ADR 0025): the keys that let the command line, scripts and the SDK act as you. The list shows
 * each by its name and first characters, its scope, and when it was made and last used; the key itself is shown once,
 * when it's made, and never again. A key makes everything but another key, a machine or your notification choices.
 */
export function ApiKeys() {
  useTitle("API keys");
  // The list isn't what the screen paints first, so it's asked for once it has painted: a request made before the
  // first paint counts against the speed budgets (ADR 0018).
  const painted = useAfterPaint();
  const keys = useApiKeys(painted);
  const revoke = useRevokeKey();
  const [revoking, setRevoking] = useState<ApiKey | null>(null);
  const since = staleSince(keys);

  return (
    <AccountFrame trail={[{ label: "Account", href: "/account/" }]} title="API keys">
      {since !== null && <StaleNotice updatedAt={since} />}
      <CreateKey />
      <SettingsSection
        id="keys-title"
        title="Your keys"
        rows={false}
        description="Treat a key like a password: it works until you revoke it."
      >
        {revoke.isError && <Banner tone="danger">{problemMessage(revoke.error)}</Banner>}
        {keys.data ? (
          keys.data.keys.length === 0 ? (
            <EmptyState panel title="No keys yet">
              Make one above, or run <span className="font-semibold">idleo login</span> in a terminal, which
              makes one for that computer.
            </EmptyState>
          ) : (
            <DataTable fixed caption="Your API keys" columns={COLUMNS}>
              {keys.data.keys.map((key) => (
                <KeyRow key={key.id} apiKey={key} onRevoke={() => setRevoking(key)} />
              ))}
            </DataTable>
          )
        ) : keys.isError ? (
          <ErrorState
            error={keys.error}
            what="your API keys"
            onRetry={() => void keys.refetch()}
            retrying={keys.isFetching}
          />
        ) : (
          <div role="status" aria-label="Loading your API keys">
            <DataTable fixed caption="Your API keys" columns={COLUMNS}>
              {[0, 1].map((row) => (
                <DataRow key={row}>
                  <DataCell>
                    <SkeletonLine size="small" width="w-32" />
                  </DataCell>
                  <DataCell className="hidden md:table-cell" />
                  <DataCell className={WIDE} />
                  <DataCell className={WIDE} />
                  <DataCell />
                  <DataCell />
                </DataRow>
              ))}
            </DataTable>
          </div>
        )}
      </SettingsSection>
      {revoking !== null && (
        <Suspense fallback={null}>
          <RevokeDialog
            name={revoking.name}
            open
            revoking={revoke.isPending}
            error={revoke.isError ? <Banner tone="danger">{problemMessage(revoke.error)}</Banner> : null}
            onOpenChange={(open) => {
              if (!open) {
                setRevoking(null);
                revoke.reset();
              }
            }}
            onRevoke={() => {
              revoke.mutate(revoking.id, { onSuccess: () => setRevoking(null) });
            }}
          />
        </Suspense>
      )}
    </AccountFrame>
  );
}

/** What a key may do and when it was made have no room below 1200 px, beside the sidebar. */
const WIDE = "hidden xl:table-cell";
const COLUMNS = [
  { label: "Name" },
  { label: "Starts with", width: "w-40", wide: true },
  { label: "Access", width: cn("w-28", WIDE) },
  { label: "Made", width: cn("w-28", WIDE) },
  { label: "Last used", width: "w-28" },
  { label: "Action", width: "w-24", hidden: true },
];

function KeyRow({ apiKey, onRevoke }: { apiKey: ApiKey; onRevoke: () => void }) {
  return (
    <DataRow>
      <DataCell>
        <span className="block truncate font-medium text-ink" title={apiKey.name}>
          {apiKey.name}
        </span>
      </DataCell>
      <DataCell className="hidden font-mono text-caption text-ink-subtle md:table-cell">
        {apiKey.prefix}…
      </DataCell>
      <DataCell className={cn(WIDE, "whitespace-nowrap text-ink-muted")}>{SCOPES[apiKey.scope]}</DataCell>
      <DataCell className={cn(WIDE, "whitespace-nowrap text-ink-subtle")}>
        <RelativeTime value={apiKey.createdAt} />
      </DataCell>
      <DataCell className="whitespace-nowrap text-ink-subtle">
        {apiKey.lastUsedAt ? <RelativeTime value={apiKey.lastUsedAt} /> : "never used"}
      </DataCell>
      <DataCell className="text-end">
        <Button variant="ghost" aria-label={`Revoke ${apiKey.name}`} onClick={onRevoke}>
          Revoke
        </Button>
      </DataCell>
    </DataRow>
  );
}
