import { cn } from "@/lib/cn";
import { DataCell, DataRow, DataTable } from "@/components/ui/DataTable";
import { SettingsSection } from "./SettingsSection";
import { useApiKeys, useRevokeKey, type ApiKey } from "@/api/keys";
import { AccountFrame } from "@/components/shell/AccountFrame";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { EmptyState, ErrorState, StaleNotice, staleSince } from "@/components/ui/States";
import { RelativeTime } from "@/components/ui/Time";
import { problemMessage } from "@/lib/problems";
import { useAfterPaint } from "@/lib/after-first-screen";
import { useNow } from "@/lib/clock";
import { countryName } from "@/lib/countries";
import { formatMoney } from "@/lib/money";
import { formatDay } from "@/lib/time";
import { useTitle } from "@/lib/title";
import { CreateKey } from "./CreateKey";
import { accessOf, longUnused, scopeWords, UNUSED_DAYS } from "./key-scopes";

/**
 * Account → API keys (ADR 0025): the keys that let the command line, scripts and the SDK act as you. The list shows
 * each by its name and first characters, what it may do, when it ends, what it has spent of its limit and when and from
 * which country it was last used; the key itself is shown once, when it's made, and never again. One press revokes (ADR 0088): a
 * key that has leaked is stopped at once, and another is quickly made.
 */
export function ApiKeys() {
  useTitle("API keys");
  // The list isn't what the screen paints first, so it's asked for once it has painted: a request made before the
  // first paint counts against the speed budgets (ADR 0018).
  const painted = useAfterPaint();
  const keys = useApiKeys(painted);
  const revoke = useRevokeKey();
  const since = staleSince(keys);

  return (
    <AccountFrame trail={[{ label: "Account", href: "/account/" }]} title="API keys">
      {since !== null && <StaleNotice updatedAt={since} />}
      <CreateKey />
      <SettingsSection
        id="keys-title"
        title="Your keys"
        rows={false}
        description="Treat a key like a password: anyone who has it can use it. Revoke stops it at once, for good."
      >
        {revoke.isError && <Banner tone="danger">{problemMessage(revoke.error)}</Banner>}
        {revoke.isSuccess && (
          <p role="status" className="text-small" data-testid="revoked">
            Revoked {revoke.variables.name}. Anything using it has stopped.
          </p>
        )}
        {keys.data ? (
          keys.data.keys.length === 0 ? (
            <EmptyState panel title="No keys yet">
              Make one above, or run <span className="font-semibold">idleo login</span> in a terminal, which
              makes one for that computer.
            </EmptyState>
          ) : (
            <DataTable fixed caption="Your API keys" columns={COLUMNS}>
              {keys.data.keys.map((key) => (
                <KeyRow
                  key={key.id}
                  apiKey={key}
                  revoking={revoke.isPending && revoke.variables.id === key.id}
                  onRevoke={() => revoke.mutate(key)}
                />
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

function KeyRow({ apiKey, revoking, onRevoke }: { apiKey: ApiKey; revoking: boolean; onRevoke: () => void }) {
  const now = useNow("half-minute");
  const about = [
    apiKey.expiresAt && `Stops ${formatDay(apiKey.expiresAt)}`,
    apiKey.monthlyLimit != null &&
      `${formatMoney(apiKey.monthlySpent, apiKey.currency)} of ${formatMoney(apiKey.monthlyLimit, apiKey.currency)} this month`,
  ].filter(Boolean);
  return (
    <DataRow>
      <DataCell>
        <span className="block truncate font-medium text-ink" title={apiKey.name}>
          {apiKey.name}
        </span>
        {about.length > 0 && <span className="block text-caption text-ink-subtle">{about.join(" · ")}</span>}
        {longUnused(apiKey, now) && (
          <span className="block text-caption text-warning" data-testid="unused">
            Not used for {UNUSED_DAYS} days. If you don&apos;t need it, revoke it.
          </span>
        )}
      </DataCell>
      <DataCell className="hidden font-mono text-caption text-ink-subtle md:table-cell">
        {apiKey.prefix}…
      </DataCell>
      <DataCell className={cn(WIDE, "whitespace-nowrap text-ink-muted")}>
        <span title={scopeWords(apiKey.scopes).join(", ")}>{accessOf(apiKey)}</span>
      </DataCell>
      <DataCell className={cn(WIDE, "whitespace-nowrap text-ink-subtle")}>
        <RelativeTime value={apiKey.createdAt} />
      </DataCell>
      <DataCell className="text-ink-subtle">
        {apiKey.lastUsedAt ? (
          <>
            <RelativeTime value={apiKey.lastUsedAt} />
            {apiKey.lastUsedCountry && (
              <span className="block truncate text-caption">{countryName(apiKey.lastUsedCountry)}</span>
            )}
          </>
        ) : (
          "never used"
        )}
      </DataCell>
      <DataCell className="text-end">
        <Button variant="ghost" busy={revoking} aria-label={`Revoke ${apiKey.name}`} onClick={onRevoke}>
          Revoke
        </Button>
      </DataCell>
    </DataRow>
  );
}
