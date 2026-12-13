import { useState } from "react";
import { languages } from "virtual:words";
import { useMarkets, useSaveRegion } from "@/api/markets";
import type { components } from "@/api/schema.gen";
import { Button } from "@/components/ui/Button";
import { Skeleton, SkeletonLine } from "@/components/ui/Skeleton";
import { countryName } from "@/lib/countries";
import { problemMessage } from "@/lib/problems";
import { ROW } from "./NameRow";

const SELECT =
  "min-h-control pointer-coarse:min-h-touch w-full rounded-control border border-control bg-surface-1 px-button text-body text-ink";

/** Every time zone the browser knows, the one in use among them. */
const zones = (now: string): string[] => [...new Set([now, ...Intl.supportedValuesOf("timeZone")])].sort();

const languageName = (code: string): string =>
  new Intl.DisplayNames([code], { type: "language" }).of(code) ?? code;

type Region = components["schemas"]["AccountRegion"];

/** The row, in place from the first paint: its words come with the account, and move nothing. */
export function RegionRow({ region }: { region: Region | undefined }) {
  return region ? (
    <KnownRegion region={region} />
  ) : (
    <div className={ROW}>
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <p className="text-small font-medium text-ink-subtle">Country and time</p>
        <SkeletonLine size="body" width="w-2/3" />
      </div>
      <Skeleton className="h-control pointer-coarse:h-touch w-16" />
    </div>
  );
}

/**
 * Where the account is and how it reads (ADR 0066): its country, which decides its currency, and its time zone; and its language,
 * once there's more than English. The server refuses a country once the account has had money, and says why.
 */
function KnownRegion({ region }: { region: Region }) {
  const [editing, setEditing] = useState(false);
  const save = useSaveRegion();
  const markets = useMarkets(editing);
  const [country, setCountry] = useState(region.country);
  const [timeZone, setTimeZone] = useState(region.timeZone);
  const [language, setLanguage] = useState(region.language);
  const spoken = ["en", ...Object.keys(languages)];
  const close = () => {
    setEditing(false);
    save.reset();
  };
  if (!editing) {
    return (
      <div className={ROW}>
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="text-small font-medium text-ink-subtle">Country and time</p>
          <p className="text-body break-words text-ink">
            {countryName(region.country)}, {region.currency} · {region.timeZone.replaceAll("_", " ")}
          </p>
        </div>
        <Button
          variant="secondary"
          aria-label="Edit your country and time zone"
          onClick={() => {
            setCountry(region.country);
            setTimeZone(region.timeZone);
            setLanguage(region.language);
            setEditing(true);
          }}
        >
          Edit
        </Button>
      </div>
    );
  }
  return (
    <form
      className="flex flex-col gap-4 py-4"
      onSubmit={(event) => {
        event.preventDefault();
        save.mutate(
          {
            // Only what changed: the same country again would still be asked whether it may move.
            ...(country === region.country ? {} : { country }),
            ...(timeZone === region.timeZone ? {} : { timeZone }),
            ...(language === region.language ? {} : { language }),
          },
          { onSuccess: close },
        );
      }}
    >
      <label className="flex flex-col gap-1 text-small font-medium">
        Country
        <select className={SELECT} value={country} onChange={(event) => setCountry(event.target.value)}>
          {[...new Set([region.country, ...(markets.data?.countries.map((market) => market.country) ?? [])])]
            .map((code) => ({ code, name: countryName(code) }))
            .sort((a, b) => a.name.localeCompare(b.name))
            .map(({ code, name }) => (
              <option key={code} value={code}>
                {name}
              </option>
            ))}
        </select>
      </label>
      <label className="flex flex-col gap-1 text-small font-medium">
        Time zone
        <select className={SELECT} value={timeZone} onChange={(event) => setTimeZone(event.target.value)}>
          {zones(region.timeZone).map((zone) => (
            <option key={zone} value={zone}>
              {zone.replaceAll("_", " ")}
            </option>
          ))}
        </select>
      </label>
      {spoken.length > 1 && (
        <label className="flex flex-col gap-1 text-small font-medium">
          Language
          <select className={SELECT} value={language} onChange={(event) => setLanguage(event.target.value)}>
            {spoken.map((code) => (
              <option key={code} value={code}>
                {languageName(code)}
              </option>
            ))}
          </select>
        </label>
      )}
      <p className="text-small text-ink-subtle">
        Your country decides the currency you pay and are paid in, so it can&apos;t change once your account
        has had money in it.
      </p>
      {save.error && (
        <p role="alert" className="text-small text-danger">
          {problemMessage(save.error)}
        </p>
      )}
      <div className="flex gap-2">
        <Button type="submit" busy={save.isPending}>
          Save
        </Button>
        <Button variant="ghost" onClick={close}>
          Cancel
        </Button>
      </div>
    </form>
  );
}
