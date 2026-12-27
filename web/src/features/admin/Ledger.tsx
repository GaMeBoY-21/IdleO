import { bookDayEnd } from "@/lib/books";
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { FilterBar } from "@/components/ui/FilterBar";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { Link, useSearch } from "wouter";
import { Money as Paise } from "@/components/ui/Money";
import { RelativeTime } from "@/components/ui/Time";
import { ADMIN, adminApi, adminData } from "./api";
import { word } from "./words";
import { recordHref } from "./links";
import {
  AdminPage,
  Cell,
  Empty,
  Id,
  PagedView,
  QueryView,
  Row,
  Section,
  SmallField,
  Table,
  CurrencyChoice,
} from "./ui";
import { ListBar } from "./Lists";
import { useListView } from "./listView";

/** A moment as the API takes it, from a date (the end of that day of the books) or left empty for now. */
export function momentOf(date: string): string | undefined {
  return bookDayEnd(date) ?? undefined;
}

/** Where an entry list for these filters is, on this screen. */
export function ledgerHref(filters: Record<string, string | undefined>): string {
  const query = new URLSearchParams(
    Object.entries(filters).filter(
      (entry): entry is [string, string] => entry[1] !== undefined && entry[1] !== "",
    ),
  );
  return `/admin/ledger/?${query.toString()}`;
}

const ACCOUNT_COLUMNS = ["Account", "Type", "What it holds", "Balance"];
const TRIAL_COLUMNS = ["Account", "Debit", "Credit"];
const ENTRY_COLUMNS = ["When", "Transaction", "Account", "Owner", "Amount", "For"];
const LEG_COLUMNS = ["Account", "Owner", "Debit", "Credit"];

/**
 * The ledger (ADR 0055): the chart of accounts with each balance at a moment, for the platform or one owner; the trial
 * balance; the entries, filtered and exported; and one transaction with every leg and where it came from.
 */
export function Ledger() {
  const search = new URLSearchParams(useSearch());
  const txn = search.get("txn") ?? "";
  return (
    <AdminPage title="Ledger">
      {txn !== "" && <Transaction txn={txn} />}
      <Chart />
      <TrialBalance />
      <Entries
        initial={{
          account: search.get("account") ?? "",
          owner: search.get("owner") ?? "",
          refType: search.get("refType") ?? "",
          currency: search.get("currency") ?? "",
          from: search.get("from") ?? "",
          to: search.get("to") ?? "",
          txn: "",
        }}
      />
    </AdminPage>
  );
}

function Chart() {
  const [form, setForm] = useState({ at: "", owner: "" });
  const [asked, setAsked] = useState(form);
  const [currency, setCurrency] = useState("");
  const accounts = useQuery({
    queryKey: [ADMIN, "ledger-accounts", asked, currency],
    queryFn: () =>
      adminData(
        adminApi.GET("/admin/v1/ledger/accounts", {
          params: {
            query: {
              ...(momentOf(asked.at) ? { at: momentOf(asked.at) } : {}),
              ...(asked.owner ? { owner: asked.owner } : {}),
              ...(currency ? { currency } : {}),
            },
          },
        }),
      ),
  });
  return (
    <Section title="Chart of accounts">
      <FilterBar
        onSubmit={() => {
          setAsked({ at: form.at.trim(), owner: form.owner.trim() });
          // Another owner's money is in their own.
          setCurrency("");
        }}
      >
        <SmallField
          label="At the end of, empty for now"
          takes="day"
          value={form.at}
          onChange={(at) => setForm({ ...form, at })}
          width="w-64"
        />
        <SmallField
          label="For one owner (user or host id)"
          takes="id"
          value={form.owner}
          onChange={(owner) => setForm({ ...form, owner })}
          width="w-72"
        />
      </FilterBar>
      <QueryView query={accounts} what="the chart of accounts">
        {(chart) => (
          <>
            <CurrencyChoice currencies={chart.currencies} value={chart.currency} onChange={setCurrency} />
            <Table caption="Chart of accounts" name="accounts" columns={ACCOUNT_COLUMNS}>
              {chart.accounts.map((account) => (
                <Row key={account.account}>
                  <Cell>
                    <Link
                      href={ledgerHref({
                        account: account.account,
                        owner: chart.owner ?? undefined,
                        currency: chart.currency,
                      })}
                      className="underline"
                    >
                      {word(account.account)}
                    </Link>
                  </Cell>
                  <Cell>
                    {account.type}
                    <span className="block text-caption text-ink-subtle">
                      {account.normalSide === "debit" ? "raised by debits" : "raised by credits"}
                      {account.owned && ", owned"}
                    </span>
                  </Cell>
                  <Cell className="max-w-prose text-small">{account.description}</Cell>
                  <Cell className="tabular">
                    <Paise paise={account.balancePaise} currency={chart.currency} />
                  </Cell>
                </Row>
              ))}
            </Table>
          </>
        )}
      </QueryView>
    </Section>
  );
}

function TrialBalance() {
  const [form, setForm] = useState("");
  const [asked, setAsked] = useState("");
  const [currency, setCurrency] = useState("");
  const trial = useQuery({
    queryKey: [ADMIN, "trial-balance", asked, currency],
    queryFn: () =>
      adminData(
        adminApi.GET("/admin/v1/ledger/trial-balance", {
          params: {
            query: {
              ...(momentOf(asked) ? { at: momentOf(asked) } : {}),
              ...(currency ? { currency } : {}),
            },
          },
        }),
      ),
  });
  return (
    <Section title="Trial balance">
      <FilterBar onSubmit={() => setAsked(form.trim())}>
        <SmallField
          label="At the end of, empty for now"
          takes="day"
          value={form}
          onChange={setForm}
          width="w-64"
        />
      </FilterBar>
      <QueryView query={trial} what="the trial balance">
        {(balance) => (
          <>
            <CurrencyChoice currencies={balance.currencies} value={balance.currency} onChange={setCurrency} />
            {balance.balanced ? (
              <p className="text-small text-ink-subtle">
                <StatusChip size="sm" domain="ledger" state="balanced" /> Debits{" "}
                <Paise paise={balance.debitsPaise} currency={balance.currency} /> equal credits{" "}
                <Paise paise={balance.creditsPaise} currency={balance.currency} />.
              </p>
            ) : (
              <p role="alert" className="rounded-control border border-danger p-4 text-small text-danger">
                The ledger doesn&apos;t balance: debits{" "}
                <Paise paise={balance.debitsPaise} currency={balance.currency} />, credits{" "}
                <Paise paise={balance.creditsPaise} currency={balance.currency} />. This pages the on-call
                admin; see the runbook&apos;s &ldquo;Ledger unbalanced&rdquo;.
              </p>
            )}
            <Table caption="Trial balance" name="trial-balance" columns={TRIAL_COLUMNS}>
              {balance.accounts
                .filter((row) => row.debitPaise !== 0 || row.creditPaise !== 0)
                .map((row) => (
                  <Row key={row.account}>
                    <Cell>{word(row.account)}</Cell>
                    <Cell className="tabular">
                      {row.debitPaise ? <Paise paise={row.debitPaise} currency={balance.currency} /> : ""}
                    </Cell>
                    <Cell className="tabular">
                      {row.creditPaise ? <Paise paise={row.creditPaise} currency={balance.currency} /> : ""}
                    </Cell>
                  </Row>
                ))}
            </Table>
          </>
        )}
      </QueryView>
    </Section>
  );
}

function Transaction({ txn }: { txn: string }) {
  const found = useQuery({
    queryKey: [ADMIN, "ledger-transaction", txn],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/ledger/transactions/{id}", { params: { path: { id: txn } } })),
  });
  return (
    <Section title="Transaction">
      <QueryView query={found} what="the transaction">
        {(transaction) => (
          <>
            <p className="text-small text-ink-subtle">
              <Id value={transaction.txnId} /> <RelativeTime value={transaction.createdAt} />, from{" "}
              {transaction.source.page && transaction.source.pageId ? (
                <Link
                  href={recordHref(transaction.source.page, transaction.source.pageId)}
                  className="underline"
                >
                  {word(transaction.source.refType)}
                </Link>
              ) : (
                transaction.source.refType
              )}{" "}
              <Id value={transaction.source.refId} />
            </p>
            <Table caption="Every leg of the transaction" name="legs" columns={LEG_COLUMNS}>
              {transaction.legs.map((leg) => (
                <Row key={leg.id}>
                  <Cell>{word(leg.account)}</Cell>
                  <Cell>{leg.ownerId ? <Id value={leg.ownerId} page="user" /> : "—"}</Cell>
                  <Cell className="tabular">
                    {leg.direction === "debit" ? (
                      <Paise paise={leg.amountPaise} currency={leg.currency} />
                    ) : (
                      ""
                    )}
                  </Cell>
                  <Cell className="tabular">
                    {leg.direction === "credit" ? (
                      <Paise paise={leg.amountPaise} currency={leg.currency} />
                    ) : (
                      ""
                    )}
                  </Cell>
                </Row>
              ))}
            </Table>
          </>
        )}
      </QueryView>
    </Section>
  );
}

type EntryFilters = {
  txn: string;
  account: string;
  owner: string;
  refType: string;
  currency: string;
  from: string;
  to: string;
};

function Entries({ initial }: { initial: EntryFilters }) {
  const [form, setForm] = useState(initial);
  const [asked, setAsked] = useState(initial);
  const set = (field: keyof EntryFilters) => (value: string) => setForm({ ...form, [field]: value });
  const ready = asked.txn !== "" || asked.account !== "";
  const view = useListView();
  const query = Object.fromEntries(Object.entries(asked).filter(([, value]) => value !== ""));
  const entries = useInfiniteQuery({
    queryKey: [ADMIN, "ledger", asked, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/ledger", {
          params: { query: { ...query, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
    enabled: ready,
  });
  return (
    <Section title="Entries">
      <div className="list-head">
        <FilterBar
          onSubmit={() =>
            setAsked(Object.fromEntries(Object.entries(form).map(([k, v]) => [k, v.trim()])) as EntryFilters)
          }
        >
          <SmallField label="Transaction id" takes="id" value={form.txn} onChange={set("txn")} width="w-72" />
          <SmallField label="Or an account" value={form.account} onChange={set("account")} />
          <SmallField
            label="Its owner (user or host id)"
            takes="id"
            value={form.owner}
            onChange={set("owner")}
            width="w-72"
          />
          <SmallField label="Cause" value={form.refType} onChange={set("refType")} />
          <SmallField label="Currency (like INR)" value={form.currency} onChange={set("currency")} />
          <SmallField label="From" placeholder="2026-10-07T00:00Z" value={form.from} onChange={set("from")} />
          <SmallField label="Before" placeholder="2026-10-08T00:00Z" value={form.to} onChange={set("to")} />
        </FilterBar>
        {ready && <ListBar list="ledger" tags={false} extra={query} />}
      </div>
      {ready ? (
        <PagedView
          query={entries}
          what="the ledger"
          items={(page) => page.entries}
          empty={<Empty title="No entries" />}
        >
          {(rows) => (
            <Table
              caption="Ledger entries"
              list="ledger"
              sorts={{ When: "createdAt", Amount: "amount" }}
              columns={ENTRY_COLUMNS}
            >
              {rows.map((entry) => (
                <Row key={entry.id}>
                  <Cell>
                    <RelativeTime value={entry.createdAt} />
                  </Cell>
                  <Cell>
                    <Link href={ledgerHref({ txn: entry.txnId })} className="underline">
                      <Id value={entry.txnId} />
                    </Link>
                  </Cell>
                  <Cell>{word(entry.account)}</Cell>
                  <Cell>{entry.ownerId ? <Id value={entry.ownerId} page="user" /> : "—"}</Cell>
                  <Cell className="tabular">
                    {entry.direction === "debit" ? "−" : "+"}
                    <Paise paise={entry.amountPaise} currency={entry.currency} />
                  </Cell>
                  <Cell>
                    {word(entry.refType)} <Id value={entry.refId} />
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
        </PagedView>
      ) : (
        <Empty title="Look something up">
          Open an account above, or give a transaction id, or an account and its owner.
        </Empty>
      )}
    </Section>
  );
}
