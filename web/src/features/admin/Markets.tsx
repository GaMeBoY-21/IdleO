import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import type { components } from "@/api/schema.gen";
import { Field } from "@/components/ui/Field";
import { StatusChip } from "@/components/ui/StatusChip";
import { countryName } from "@/lib/countries";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { ActionButton } from "./permissions";
import { AdminPage, Cell, Empty, QueryView, Row, Section, SmallField, SmallSelect, Table } from "./ui";

type Market = components["schemas"]["AdminMarket"];
type Uses = Omit<components["schemas"]["MarketSettingsRequest"], "reason">;
type Side = "renting" | "hosting";
type Acting = { market: Market; side: Side; open: boolean };

const COLUMNS = [
  "Country",
  "Renting",
  "Hosting",
  "Currency",
  "Payments",
  "Payouts",
  "Tax",
  "Legal texts",
  "",
];

/**
 * Every country (ADR 0066): what's open there and what it uses. Closing one is immediate; opening one is a request another
 * admin approves, refused, saying what's missing, until its payments, payouts, tax and final legal texts exist. A country
 * under comprehensive sanctions has no switch.
 */
export function Markets() {
  const client = useQueryClient();
  const [query, setQuery] = useState("");
  const [show, setShow] = useState("open");
  const [acting, setActing] = useState<Acting | null>(null);
  const [setting, setSetting] = useState<Market | null>(null);
  const markets = useQuery({
    queryKey: [ADMIN, "markets"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/markets")),
  });
  const wanted = query.trim().toLowerCase();
  const matches = (market: Market) =>
    wanted === ""
      ? show === "all" || market.renting || market.hosting
      : market.country.toLowerCase() === wanted || countryName(market.country).toLowerCase().includes(wanted);
  return (
    <AdminPage title="Countries">
      <Section title="Where IdleO is open">
        <div className="flex flex-wrap items-end gap-4">
          <Field
            label="Find a country"
            name="country"
            type="search"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
          />
          <SmallSelect
            label="Show"
            value={show}
            onChange={setShow}
            options={[
              ["open", "Open"],
              ["all", "Every country"],
            ]}
          />
        </div>
        <QueryView query={markets} what="the countries">
          {(list) => {
            const rows = list.items.filter(matches);
            return rows.length === 0 ? (
              <Empty title="No country matches" />
            ) : (
              <Table
                caption="Countries, what's open there and what each uses"
                name="markets"
                columns={COLUMNS}
              >
                {rows.map((market) => (
                  <Row key={market.country}>
                    <Cell>
                      <span className="font-semibold">{countryName(market.country)}</span>
                      <span className="block text-caption text-ink-subtle">{market.country}</span>
                      {market.limits.length > 0 && (
                        // What people there go without while it's open with no provider's keys: "Free credit only · payouts off".
                        <span className="block text-caption font-semibold text-ink">
                          {market.limits.map((limit, at) => (
                            <span key={limit} className={at > 0 ? "lowercase" : undefined}>
                              {at > 0 && " · "}
                              {limit}
                            </span>
                          ))}
                        </span>
                      )}
                    </Cell>
                    {(["renting", "hosting"] as const).map((side) => (
                      <Cell key={side}>
                        <Switch market={market} side={side} onAct={setActing} />
                      </Cell>
                    ))}
                    <Cell>{market.currency}</Cell>
                    <Cell>{PROVIDERS[market.paymentProvider] ?? market.paymentProvider}</Cell>
                    <Cell>{PROVIDERS[market.payoutProvider] ?? market.payoutProvider}</Cell>
                    <Cell>{PROVIDERS[market.taxRules] ?? market.taxRules}</Cell>
                    <Cell>{market.legalTexts === "none" ? "None yet" : market.legalTexts.toUpperCase()}</Cell>
                    <Cell>
                      {!market.sanctioned && !market.renting && !market.hosting && (
                        <ActionButton
                          data-testid={`set-up-${market.country}`}
                          permission="markets.change"
                          variant="quiet"
                          onClick={() => setSetting(market)}
                        >
                          Set up<span className="sr-only"> {countryName(market.country)}</span>
                        </ActionButton>
                      )}
                    </Cell>
                  </Row>
                ))}
              </Table>
            );
          }}
        </QueryView>
      </Section>
      <ActionSheet
        open={acting !== null}
        onOpenChange={(open) => !open && setActing(null)}
        record={acting?.market}
        destructive={acting?.open === false}
        title={
          acting
            ? `${acting.open ? "Open" : "Close"} ${countryName(acting.market.country)} for ${acting.side}?`
            : ""
        }
        change={
          acting?.open
            ? "Another admin approves it. People there can then sign up, and everyone who asked to be told is emailed once."
            : acting?.side === "hosting"
              ? "Nobody there can add a laptop, and laptops there get no new sessions. What's running finishes, and what's owed is paid."
              : "Nobody there can sign up, add credit or book. What's running finishes."
        }
        extra={acting?.open ? <Needs market={acting.market} side={acting.side} /> : null}
        confirm={acting?.open ? "Ask to open it" : "Close it now"}
        onConfirm={async (reason) => {
          const { market, side, open } = acting!;
          const request = { params: { path: { country: market.country } }, body: { side, reason } };
          await (open
            ? adminData(adminApi.POST("/admin/v1/markets/{country}/open", request))
            : adminData(adminApi.POST("/admin/v1/markets/{country}/close", request)));
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
      {setting && <Settings key={setting.country} market={setting} onClose={() => setSetting(null)} />}
    </AdminPage>
  );
}

/** What a closed country will use once it opens, changed by a request another admin approves. */
function Settings({ market, onClose }: { market: Market; onClose: () => void }) {
  const client = useQueryClient();
  const [form, setForm] = useState<Uses>({
    paymentProvider: market.paymentProvider as Uses["paymentProvider"],
    payoutProvider: market.payoutProvider as Uses["payoutProvider"],
    taxRules: market.taxRules as Uses["taxRules"],
    language: market.language,
    legalTexts: market.legalTexts,
  });
  const choice = <K extends "paymentProvider" | "payoutProvider" | "taxRules">(
    label: string,
    field: K,
    options: Uses[K][],
  ) => (
    <SmallSelect
      label={label}
      name={field}
      value={form[field]}
      onChange={(value) => setForm({ ...form, [field]: value })}
      options={options.map((option) => [option, PROVIDERS[option] ?? option])}
    />
  );
  return (
    <ActionSheet
      open
      onOpenChange={(open) => !open && onClose()}
      record={market}
      title={`Set up ${countryName(market.country)}`}
      change="What it will use once it opens. Another admin approves it, and the country stays closed."
      extra={
        <div className="flex flex-col gap-4">
          {choice(
            "Payments",
            "paymentProvider",
            market.country === "IN" ? ["none", "razorpay"] : ["none", "stripe"],
          )}
          {choice(
            "Payouts",
            "payoutProvider",
            market.country === "IN" ? ["none", "razorpayx"] : ["none", "stripe-connect"],
          )}
          {choice("Tax", "taxRules", market.country === "IN" ? ["none", "india"] : ["none", "stripe-tax"])}
          <SmallField
            label="Language (like en or pt-BR)"
            value={form.language}
            onChange={(language) => setForm({ ...form, language: language.trim() })}
          />
          <SmallField
            label="Legal texts (a set's name, like eu, or none)"
            value={form.legalTexts}
            onChange={(texts) => setForm({ ...form, legalTexts: texts.trim().toLowerCase() })}
          />
        </div>
      }
      confirm="Ask to change it"
      onConfirm={async (reason) => {
        await adminData(
          adminApi.POST("/admin/v1/markets/{country}/settings", {
            params: { path: { country: market.country } },
            body: { ...form, reason },
          }),
        );
        await client.invalidateQueries({ queryKey: [ADMIN] });
      }}
    />
  );
}

/** Who takes payments, pays hosts and works out tax, as an admin reads them. */
const PROVIDERS: Record<string, string> = {
  none: "None yet",
  razorpay: "Razorpay",
  razorpayx: "RazorpayX",
  stripe: "Stripe",
  "stripe-connect": "Stripe Connect",
  "stripe-tax": "Stripe Tax",
  india: "GST and TDS",
};

function Switch({ market, side, onAct }: { market: Market; side: Side; onAct: (acting: Acting) => void }) {
  if (market.sanctioned) {
    return <StatusChip size="sm" domain="market" state="sanctioned" />;
  }
  const open = market[side];
  return (
    <div className="flex items-center gap-2">
      <StatusChip size="sm" domain="market" state={open ? "open" : "closed"} />
      <ActionButton
        data-testid={`${open ? "close" : "open"}-${market.country}-${side}`}
        permission="markets.change"
        variant="quiet"
        onClick={() => onAct({ market, side, open: !open })}
      >
        {open ? "Close" : "Open"}
        <span className="sr-only">
          {" "}
          {countryName(market.country)} for {side}
        </span>
      </ActionButton>
    </div>
  );
}

/** What a country still needs before it opens, and how many people are waiting for it. */
function Needs({ market, side }: { market: Market; side: Side }) {
  const detail = useQuery({
    queryKey: [ADMIN, "market", market.country],
    queryFn: () =>
      adminData(
        adminApi.GET("/admin/v1/markets/{country}", { params: { path: { country: market.country } } }),
      ),
  });
  return (
    <QueryView query={detail} what="what it needs">
      {(found) => {
        const needs = side === "renting" ? found.rentingNeeds : found.hostingNeeds;
        const waiting = side === "renting" ? found.rentingWaiting : found.hostingWaiting;
        return (
          <div className="flex flex-col gap-2 text-small">
            {needs.length === 0 ? (
              <p>Everything it needs is there.</p>
            ) : (
              <>
                <p className="font-semibold">It can&apos;t open yet:</p>
                <ul className="list-disc ps-6">
                  {needs.map((need) => (
                    <li key={need}>{need}</li>
                  ))}
                </ul>
              </>
            )}
            <p className="text-ink-subtle">
              {waiting === 1 ? "1 person is waiting for it." : `${waiting} people are waiting for it.`}
            </p>
          </div>
        );
      }}
    </QueryView>
  );
}
